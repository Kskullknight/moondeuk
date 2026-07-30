package kr.moondeuk.api.connection.infrastructure.notion;

import tools.jackson.databind.JsonNode;
import kr.moondeuk.api.connection.domain.NotionParent;
import kr.moondeuk.api.connection.domain.NotionTreePolicy;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;

@Slf4j
@Component
public class RestClientNotionApiClient implements NotionApiClient {

    // 잘린 블록 해소의 폭주 방지 — 응답당 unknown_block_ids는 최대 100개다
    private static final int MAX_FOLLOW_UP_DEPTH = 3;
    private static final int MAX_FOLLOW_UP_CALLS = 200;

    // 마크다운 본문에 남는 자리표시자. embed·bookmark 같은 미지원 블록도 같은 태그로 오므로
    // 해소 대상은 태그 스캔이 아니라 unknown_block_ids 배열이 정한다.
    private static final Pattern UNKNOWN_TAG = Pattern.compile("<unknown\\b[^>]*/>");
    private static final Pattern URL_ATTRIBUTE = Pattern.compile("url\\s*=\\s*\"([^\"]*)\"");

    private final RestClient restClient;
    private final NotionProperties properties;
    private final NotionTreePolicy treePolicy;

    public RestClientNotionApiClient(RestClient notionRestClient, NotionProperties properties,
                                     NotionTreePolicy treePolicy) {
        this.restClient = notionRestClient;
        this.properties = properties;
        this.treePolicy = treePolicy;
    }

    @Override
    public NotionWorkspaceInfo exchangeCode(String code) {
        String basicAuth = Base64.getEncoder().encodeToString(
                (properties.clientId() + ":" + properties.clientSecret()).getBytes(StandardCharsets.UTF_8));

        JsonNode response = call(() -> restClient.post()
                .uri("/v1/oauth/token")
                .header(HttpHeaders.AUTHORIZATION, "Basic " + basicAuth)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "grant_type", "authorization_code",
                        "code", code,
                        "redirect_uri", properties.redirectUri()))
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    logNotionError("토큰 교환", req, res);
                    throw new NotionApiException("노션 토큰 교환에 실패했습니다: " + res.getStatusCode());
                })
                .body(JsonNode.class));

        return new NotionWorkspaceInfo(
                response.path("access_token").asText(),
                response.path("workspace_id").asText(),
                response.path("workspace_name").asText(),
                response.path("bot_id").asText());
    }

    @Override
    public List<NotionPageNode> searchAllPages(String accessToken) {
        List<JsonNode> results = new ArrayList<>();
        String cursor = null;
        do {
            JsonNode response = search(accessToken, null, cursor);
            response.path("results").forEach(results::add);
            cursor = response.path("has_more").asBoolean(false)
                    ? response.path("next_cursor").asText(null)
                    : null;
        } while (cursor != null);
        return toNodes(results);
    }

    @Override
    public List<NotionPageNode> searchPagesByQuery(String accessToken, String query) {
        JsonNode response = search(accessToken, query, null);
        List<JsonNode> results = new ArrayList<>();
        response.path("results").forEach(results::add);
        return toNodes(results);
    }

    @Override
    public NotionPageMarkdown fetchPageMarkdown(String accessToken, String notionPageId) {
        MarkdownPayload root = requestPageMarkdown(accessToken, notionPageId);

        String markdown = root.markdown();
        List<NotionPageMarkdown.UnresolvedBlock> unresolved = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        Deque<PendingBlock> pending = new ArrayDeque<>();
        root.unknownBlockIds().forEach(id -> pending.add(new PendingBlock(id, 1)));

        int calls = 0;
        while (!pending.isEmpty()) {
            PendingBlock block = pending.poll();
            String normalizedId = normalizeBlockId(block.blockId());
            // 같은 블록이 본문에 여러 번 나와도 조회는 한 번이면 된다. 순환 참조도 여기서 끊긴다
            if (!visited.add(normalizedId)) {
                continue;
            }

            String tagUrl = findTagUrl(markdown, normalizedId);
            if (tagUrl == null) {
                // 자리를 못 찾은 내용을 문서 끝에 붙이면 문맥이 뒤틀린다 — 붙이지 않고 보고한다
                unresolved.add(new NotionPageMarkdown.UnresolvedBlock(block.blockId(), null));
                continue;
            }
            if (block.depth() > MAX_FOLLOW_UP_DEPTH || calls >= MAX_FOLLOW_UP_CALLS) {
                unresolved.add(new NotionPageMarkdown.UnresolvedBlock(block.blockId(), tagUrl));
                continue;
            }

            calls++;
            Optional<MarkdownPayload> payload = requestBlockMarkdown(accessToken, block.blockId());
            if (payload.isEmpty()) {
                // 404 = 연결에 권한이 없는 블록. 태그를 지우면 누락 흔적까지 사라지므로 그대로 둔다
                unresolved.add(new NotionPageMarkdown.UnresolvedBlock(block.blockId(), tagUrl));
                continue;
            }
            markdown = replaceTags(markdown, normalizedId, payload.get().markdown());
            int childDepth = block.depth() + 1;
            payload.get().unknownBlockIds().forEach(id -> pending.add(new PendingBlock(id, childDepth)));
        }

        if (!unresolved.isEmpty()) {
            log.warn("노션 페이지 {}의 블록 {}건을 채워 넣지 못했습니다 (조회 {}회)",
                    notionPageId, unresolved.size(), calls);
        }
        return new NotionPageMarkdown(markdown, List.copyOf(unresolved));
    }

    // 잘린 블록은 응답당 최대 100개까지 실려 오고 후속 응답이 또 잘릴 수 있다.
    // 한 페이지 때문에 노션 API를 무한정 두드리지 않도록 깊이와 총 호출 수를 함께 묶는다.
    private record PendingBlock(String blockId, int depth) {
    }

    private record MarkdownPayload(String markdown, List<String> unknownBlockIds) {
    }

    // 페이지 자체가 없으면 진짜 실패다
    private MarkdownPayload requestPageMarkdown(String accessToken, String notionPageId) {
        try {
            return requestMarkdown(accessToken, notionPageId);
        } catch (BlockUnavailableException e) {
            throw new NotionApiException("노션 마크다운 조회에 실패했습니다: 404 NOT_FOUND");
        }
    }

    // 후속 블록의 404는 "연결에 권한이 없다"는 뜻이라 실패가 아니라 미해소로 다룬다
    private Optional<MarkdownPayload> requestBlockMarkdown(String accessToken, String blockId) {
        try {
            return Optional.of(requestMarkdown(accessToken, blockId));
        } catch (BlockUnavailableException e) {
            return Optional.empty();
        }
    }

    // 429 재시도는 직접 하지 않는다 — RestClient가 이미 Retry-After를 존중해 재시도한다.
    // 여기서 또 감싸면 (프레임워크 재시도 × 우리 재시도)만큼 요청이 곱해져 오히려 한도를 더 밀어붙인다.
    // 그래도 429가 올라오면 재시도가 소진된 것이므로 실패로 처리한다.
    private MarkdownPayload requestMarkdown(String accessToken, String blockId) {
        String uri = "/v1/pages/" + blockId + "/markdown?include_transcript=" + properties.includeTranscript();
        JsonNode response = call(() -> restClient.get()
                .uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .retrieve()
                .onStatus(status -> status.value() == 401, (req, res) -> {
                    logNotionError("마크다운 조회", req, res);
                    throw new NotionUnauthorizedException();
                })
                .onStatus(status -> status.value() == 429, (req, res) -> {
                    logNotionError("마크다운 조회", req, res);
                    throw new NotionApiException("노션 요청 한도를 초과해 마크다운 조회에 실패했습니다.");
                })
                .onStatus(status -> status.value() == 404, (req, res) -> {
                    logNotionError("마크다운 조회", req, res);
                    throw new BlockUnavailableException();
                })
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    logNotionError("마크다운 조회", req, res);
                    throw new NotionApiException("노션 마크다운 조회에 실패했습니다: " + res.getStatusCode());
                })
                .body(JsonNode.class));

        List<String> unknownBlockIds = new ArrayList<>();
        response.path("unknown_block_ids").forEach(node -> unknownBlockIds.add(node.asText()));
        return new MarkdownPayload(response.path("markdown").asText(""), unknownBlockIds);
    }

    // 태그 속 fragment는 하이픈이 없고 unknown_block_ids는 하이픈이 있다
    private static String normalizeBlockId(String blockId) {
        return blockId.replace("-", "").toLowerCase(Locale.ROOT);
    }

    private static String findTagUrl(String markdown, String normalizedId) {
        Matcher matcher = UNKNOWN_TAG.matcher(markdown);
        while (matcher.find()) {
            String url = urlAttributeOf(matcher.group());
            if (url != null && normalizedId.equals(fragmentOf(url))) {
                return url;
            }
        }
        return null;
    }

    private static String replaceTags(String markdown, String normalizedId, String replacement) {
        Matcher matcher = UNKNOWN_TAG.matcher(markdown);
        StringBuilder result = new StringBuilder();
        int cursor = 0;
        while (matcher.find()) {
            String url = urlAttributeOf(matcher.group());
            if (url == null || !normalizedId.equals(fragmentOf(url))) {
                continue;
            }
            result.append(markdown, cursor, matcher.start());
            result.append(indentContinuationLines(replacement, lineIndentBefore(markdown, matcher.start())));
            cursor = matcher.end();
        }
        result.append(markdown.substring(cursor));
        return result.toString();
    }

    // 태그가 목록·callout 안에 있으면 끼워 넣는 본문의 둘째 줄부터도 같은 깊이여야 구조가 안 깨진다
    private static String lineIndentBefore(String markdown, int tagStart) {
        int lineStart = markdown.lastIndexOf('\n', tagStart - 1) + 1;
        int end = lineStart;
        while (end < tagStart && (markdown.charAt(end) == ' ' || markdown.charAt(end) == '\t')) {
            end++;
        }
        return markdown.substring(lineStart, end);
    }

    private static String indentContinuationLines(String text, String indent) {
        return indent.isEmpty() ? text : text.replace("\n", "\n" + indent);
    }

    private static String urlAttributeOf(String tag) {
        Matcher matcher = URL_ATTRIBUTE.matcher(tag);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String fragmentOf(String url) {
        int hash = url.lastIndexOf('#');
        return hash < 0 ? null : normalizeBlockId(url.substring(hash + 1));
    }

    private static final class BlockUnavailableException extends RuntimeException {
    }

    private JsonNode search(String accessToken, String query, String cursor) {
        Map<String, Object> body = new HashMap<>();
        body.put("page_size", 100);
        if (query != null) {
            body.put("query", query);
        }
        if (cursor != null) {
            body.put("start_cursor", cursor);
        }
        return call(() -> restClient.post()
                .uri("/v1/search")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(status -> status.value() == 401, (req, res) -> {
                    logNotionError("검색", req, res);
                    throw new NotionUnauthorizedException();
                })
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    logNotionError("검색", req, res);
                    throw new NotionApiException("노션 검색에 실패했습니다: " + res.getStatusCode());
                })
                .body(JsonNode.class));
    }

    // 2025-09-03 이후 파싱 규칙: page는 그대로, data_source는 소속 database 하나로 dedupe한다.
    // 트리에서 어디에 놓을지(또는 뺄지)는 NotionTreePolicy가 정한다.
    private List<NotionPageNode> toNodes(List<JsonNode> results) {
        List<NotionPageNode> nodes = new ArrayList<>();
        Set<String> seenDatabases = new HashSet<>();
        int discarded = 0;
        int unplaceable = 0;
        for (JsonNode result : results) {
            if (treePolicy.isDiscarded(result.path("in_trash").asBoolean(false),
                    result.path("is_archived").asBoolean(false))) {
                discarded++;
                log.debug("휴지통·보관 항목을 건너뜁니다: {}", result.path("id").asText());
                continue;
            }
            String object = result.path("object").asText();
            if (object.equals("page")) {
                JsonNode parent = result.path("parent");
                Optional<NotionTreePolicy.Placement> placement = treePolicy.placePage(parentOf(parent));
                if (placement.isEmpty()) {
                    unplaceable++;
                    log.debug("트리에 놓을 자리가 없어 페이지를 뺍니다: {} (parent.type={})",
                            result.path("id").asText(), parent.path("type").asText());
                    continue;
                }
                nodes.add(new NotionPageNode(
                        result.path("id").asText(),
                        placement.get().parentId(),
                        pageTitle(result),
                        emojiIcon(result.path("icon"))));
            } else if (object.equals("data_source")) {
                String databaseId = result.path("parent").path("database_id").asText(null);
                // 휴지통 data_source가 dedupe 자리를 선점하지 않도록 위 가드를 먼저 통과한 것만 등록한다
                if (databaseId == null || !seenDatabases.add(databaseId)) {
                    continue;
                }
                // 소속 database가 어디에 놓였는지는 database_parent에 함께 실려 온다 — 따로 조회하지 않는다
                JsonNode databaseParent = result.path("database_parent");
                Optional<NotionTreePolicy.Placement> placement = treePolicy.placeDatabase(parentOf(databaseParent));
                if (placement.isEmpty()) {
                    unplaceable++;
                    log.debug("트리에 놓을 자리가 없어 데이터베이스를 뺍니다: {} (database_parent.type={})",
                            databaseId, databaseParent.path("type").asText());
                    continue;
                }
                nodes.add(new NotionPageNode(
                        databaseId,
                        placement.get().parentId(),
                        joinPlainText(result.path("title")),
                        emojiIcon(result.path("icon"))));
            }
        }
        // 제외는 예외가 아니라 조용히 일어난다 — 누락 진단을 위해 집계를 남긴다
        log.info("노션 응답 {}건 중 {}건을 수집했습니다 (휴지통·보관 {}건, 배치 불가 {}건 제외)",
                results.size(), nodes.size(), discarded, unplaceable);
        return nodes;
    }

    private NotionParent parentOf(JsonNode parent) {
        return new NotionParent(
                parent.path("type").asText(),
                parent.path("page_id").asText(null),
                parent.path("database_id").asText(null));
    }

    private String emojiIcon(JsonNode icon) {
        return icon.path("type").asText().equals("emoji") ? icon.path("emoji").asText(null) : null;
    }

    private String pageTitle(JsonNode page) {
        JsonNode properties = page.path("properties");
        return StreamSupport.stream(properties.spliterator(), false)
                .filter(property -> property.path("type").asText().equals("title"))
                .findFirst()
                .map(property -> joinPlainText(property.path("title")))
                .orElse("");
    }

    private String joinPlainText(JsonNode richTextArray) {
        if (!richTextArray.isArray()) {
            return "";
        }
        return StreamSupport.stream(richTextArray.spliterator(), false)
                .map(rt -> rt.path("plain_text").asText(""))
                .reduce("", String::concat);
    }

    // 노션이 알려준 실패 사유(code·message)는 예외 메시지에 담기지 않고 버려진다.
    // 특히 비동기 수집은 status=FAILED 만 남아 원인을 알 수 없으므로 여기서 본문째 남긴다.
    private void logNotionError(String operation, HttpRequest request, ClientHttpResponse response) throws IOException {
        log.error("노션 {} 실패 — {} {} status={} body={}", operation,
                request.getMethod(), request.getURI(), response.getStatusCode(),
                new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8));
    }

    // 네트워크 계열 예외를 NotionApiException으로 정규화한다 (도메인 예외는 그대로 통과)
    private JsonNode call(java.util.function.Supplier<JsonNode> request) {
        try {
            return request.get();
        } catch (NotionUnauthorizedException | NotionApiException e) {
            throw e;
        } catch (RestClientException e) {
            throw new NotionApiException("노션 API 호출에 실패했습니다.", e);
        }
    }
}
