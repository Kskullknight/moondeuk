package kr.moondeuk.api.connection.infrastructure.notion;

import tools.jackson.databind.JsonNode;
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
import java.util.LinkedHashMap;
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

    // 데이터소스 확장 질의의 폭주 방지 — 200회 × 100건 = 행 2만 건이면 현재 스케일을 크게 웃돈다.
    // 상한 도달은 목록이 불완전하다는 뜻이므로 수집을 실패시킨다(불완전 목록을 저장하지 않는다).
    private static final int MAX_DATA_SOURCE_QUERY_CALLS = 200;

    // 마크다운 본문에 남는 자리표시자. embed·bookmark 같은 미지원 블록도 같은 태그로 오므로
    // 해소 대상은 태그 스캔이 아니라 unknown_block_ids 배열이 정한다.
    private static final Pattern UNKNOWN_TAG = Pattern.compile("<unknown\\b[^>]*/>");
    private static final Pattern URL_ATTRIBUTE = Pattern.compile("url\\s*=\\s*\"([^\"]*)\"");

    private final RestClient restClient;
    private final NotionProperties properties;

    public RestClientNotionApiClient(RestClient notionRestClient, NotionProperties properties) {
        this.restClient = notionRestClient;
        this.properties = properties;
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
        Set<String> visitedDataSourceIds = new HashSet<>();
        Deque<String> pendingDataSourceIds = new ArrayDeque<>();
        String cursor = null;
        do {
            JsonNode response = search(accessToken, null, cursor);
            failOnIncompleteResults(response);
            for (JsonNode result : response.path("results")) {
                results.add(result);
                enqueueDataSource(result, visitedDataSourceIds, pendingDataSourceIds);
            }
            cursor = response.path("has_more").asBoolean(false)
                    ? response.path("next_cursor").asText(null)
                    : null;
        } while (cursor != null);

        // 데이터소스 확장: search 인덱스 지연으로 안 잡힌 행 페이지를 직접 질의로 가져온다.
        // Wiki 질의 결과에는 하위 데이터소스가 섞여 올 수 있어 큐로 재귀 확장한다(visited로 순환 차단).
        int[] remainingCalls = {MAX_DATA_SOURCE_QUERY_CALLS};
        while (!pendingDataSourceIds.isEmpty()) {
            String dataSourceId = pendingDataSourceIds.poll();
            for (JsonNode row : collectDataSourceRows(accessToken, dataSourceId, remainingCalls)) {
                results.add(row);
                enqueueDataSource(row, visitedDataSourceIds, pendingDataSourceIds);
            }
        }
        if (!visitedDataSourceIds.isEmpty()) {
            log.info("노션 데이터소스 {}곳을 확장 질의했습니다 (질의 {}회)",
                    visitedDataSourceIds.size(), MAX_DATA_SOURCE_QUERY_CALLS - remainingCalls[0]);
        }

        // 같은 행이 search와 질의 양쪽에 있으면 뒤에 붙인 질의 결과가 덮어쓴다 —
        // 이 수집의 전제가 search 인덱스 지연이므로 질의 쪽 제목·아이콘이 더 최신이다.
        Map<String, NotionPageNode> merged = new LinkedHashMap<>();
        for (NotionPageNode node : toNodes(results)) {
            merged.put(node.notionPageId(), node);
        }
        return List.copyOf(merged.values());
    }

    private void enqueueDataSource(JsonNode result, Set<String> visited, Deque<String> pending) {
        if (!result.path("object").asText().equals("data_source")) {
            return;
        }
        if (result.path("in_trash").asBoolean(false)) {
            return;
        }
        String dataSourceId = result.path("id").asText();
        if (visited.add(dataSourceId)) {
            pending.add(dataSourceId);
        }
    }

    // 완주했을 때만 행을 반환한다 — 중간 실패에 부분 결과를 흘리면 전체 교체 저장이 캐시를 어중간하게 만든다.
    // 접근 불가(404)만 "그 데이터소스는 계약 밖"이라는 뜻이라 건너뛰고, 그 외 실패는 수집 전체를 실패시킨다.
    private List<JsonNode> collectDataSourceRows(String accessToken, String dataSourceId, int[] remainingCalls) {
        List<JsonNode> rows = new ArrayList<>();
        String cursor = null;
        try {
            do {
                if (remainingCalls[0] <= 0) {
                    throw new NotionApiException(
                            "노션 데이터소스 질의가 호출 상한(" + MAX_DATA_SOURCE_QUERY_CALLS + ")에 도달했습니다: " + dataSourceId);
                }
                remainingCalls[0]--;
                JsonNode response = queryDataSource(accessToken, dataSourceId, cursor);
                failOnIncompleteResults(response);
                response.path("results").forEach(rows::add);
                cursor = response.path("has_more").asBoolean(false)
                        ? response.path("next_cursor").asText(null)
                        : null;
            } while (cursor != null);
        } catch (DataSourceInaccessibleException e) {
            log.warn("접근할 수 없는 노션 데이터소스를 건너뜁니다: {}", dataSourceId);
            return List.of();
        }
        return rows;
    }

    // 노션이 서버 사정으로 일부 결과를 뺐다는 표시. 불완전한 목록을 정상 수집으로 저장하면
    // "권한 있는 모든 페이지" 보장이 조용히 깨지므로 수집을 실패시킨다(실시간 검색은 부분 결과 허용).
    private void failOnIncompleteResults(JsonNode response) {
        JsonNode reason = response.path("request_status").path("incomplete_reason");
        if (!reason.isMissingNode() && !reason.isNull()) {
            throw new NotionApiException("노션 검색 결과가 불완전합니다: " + reason.asText());
        }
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

    @Override
    public Optional<NotionPageNode> fetchPage(String accessToken, String notionPageId) {
        JsonNode page;
        try {
            page = call(() -> restClient.get()
                    .uri("/v1/pages/" + notionPageId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .onStatus(status -> status.value() == 401, (req, res) -> {
                        logNotionError("페이지 조회", req, res);
                        throw new NotionUnauthorizedException();
                    })
                    .onStatus(status -> status.value() == 404, (req, res) -> {
                        logNotionError("페이지 조회", req, res);
                        throw new BlockUnavailableException();
                    })
                    .onStatus(HttpStatusCode::isError, (req, res) -> {
                        logNotionError("페이지 조회", req, res);
                        throw new NotionApiException("노션 페이지 조회에 실패했습니다: " + res.getStatusCode());
                    })
                    .body(JsonNode.class));
        } catch (BlockUnavailableException e) {
            // 404는 실패가 아니라 "없다"는 정상 답이다 — 판단은 호출자(폴백)가 한다
            return Optional.empty();
        }
        // 휴지통·아카이브 페이지는 목록 수집(toNodes)에서도 제외된다 — 단건 조회도 같은 기준으로 "없다"고 답한다
        if (page.path("in_trash").asBoolean(false) || page.path("archived").asBoolean(false)) {
            return Optional.empty();
        }
        return Optional.of(new NotionPageNode(
                page.path("id").asText(), pageTitle(page), emojiIcon(page.path("icon"))));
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

    private static final class DataSourceInaccessibleException extends RuntimeException {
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

    private JsonNode queryDataSource(String accessToken, String dataSourceId, String cursor) {
        Map<String, Object> body = new HashMap<>();
        body.put("page_size", 100);
        if (cursor != null) {
            body.put("start_cursor", cursor);
        }
        return call(() -> restClient.post()
                .uri("/v1/data_sources/" + dataSourceId + "/query")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(status -> status.value() == 401, (req, res) -> {
                    logNotionError("데이터소스 질의", req, res);
                    throw new NotionUnauthorizedException();
                })
                .onStatus(status -> status.value() == 404, (req, res) -> {
                    logNotionError("데이터소스 질의", req, res);
                    throw new DataSourceInaccessibleException();
                })
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    logNotionError("데이터소스 질의", req, res);
                    throw new NotionApiException("노션 데이터소스 질의에 실패했습니다: " + res.getStatusCode());
                })
                .body(JsonNode.class));
    }

    // 평탄 목록 규칙: 휴지통(in_trash)만 빼고 권한 있는 모든 페이지를 담는다. parent 타입은 보지 않는다.
    // data_source(데이터베이스 컨테이너)는 목록 대상이 아니라 수집 리드다 — 행 페이지는 확장 질의로 열거한다.
    private List<NotionPageNode> toNodes(List<JsonNode> results) {
        List<NotionPageNode> nodes = new ArrayList<>();
        int trashed = 0;
        for (JsonNode result : results) {
            if (!result.path("object").asText().equals("page")) {
                continue;
            }
            if (result.path("in_trash").asBoolean(false)) {
                trashed++;
                log.debug("휴지통 페이지를 건너뜁니다: {}", result.path("id").asText());
                continue;
            }
            nodes.add(new NotionPageNode(
                    result.path("id").asText(),
                    pageTitle(result),
                    emojiIcon(result.path("icon"))));
        }
        // 제외는 예외가 아니라 조용히 일어난다 — 누락 진단을 위해 집계를 남긴다
        log.info("노션 응답 {}건 중 페이지 {}건을 수집했습니다 (휴지통 {}건 제외)",
                results.size(), nodes.size(), trashed);
        return nodes;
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
    // WARN인 이유: ERROR는 그 자체로 Sentry 이벤트가 되어, 이어서 던지는 NotionApiException을 보고하는
    // 핸들러(동기)·수집 서비스(비동기)와 겹쳐 한 장애에 이벤트가 두 개 생긴다. WARN은 브레드크럼으로 그 이벤트에 딸려간다.
    private void logNotionError(String operation, HttpRequest request, ClientHttpResponse response) throws IOException {
        log.warn("노션 {} 실패 — {} {} status={} body={}", operation,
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
