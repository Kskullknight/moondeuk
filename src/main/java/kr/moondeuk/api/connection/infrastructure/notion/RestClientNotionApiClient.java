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
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.StreamSupport;

@Slf4j
@Component
public class RestClientNotionApiClient implements NotionApiClient {

    private final RestClient restClient;
    private final NotionProperties properties;
    private final NotionTreePolicy treePolicy;
    private final NotionBlockMarkdownConverter converter = new NotionBlockMarkdownConverter();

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
    public String fetchPageMarkdown(String accessToken, String notionPageId) {
        return converter.toMarkdown(fetchChildren(accessToken, notionPageId));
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

    private List<BlockNode> fetchChildren(String accessToken, String blockId) {
        List<BlockNode> nodes = new ArrayList<>();
        String cursor = null;
        do {
            String uri = "/v1/blocks/" + blockId + "/children?page_size=100"
                    + (cursor != null ? "&start_cursor=" + cursor : "");
            JsonNode response = call(() -> restClient.get()
                    .uri(uri)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .onStatus(status -> status.value() == 401, (req, res) -> {
                        logNotionError("블록 조회", req, res);
                        throw new NotionUnauthorizedException();
                    })
                    .onStatus(HttpStatusCode::isError, (req, res) -> {
                        logNotionError("블록 조회", req, res);
                        throw new NotionApiException("노션 블록 조회에 실패했습니다: " + res.getStatusCode());
                    })
                    .body(JsonNode.class));

            for (JsonNode block : response.path("results")) {
                String type = block.path("type").asText();
                boolean descend = block.path("has_children").asBoolean(false)
                        && !type.equals("child_page")
                        && !type.equals("child_database");
                List<BlockNode> children = descend
                        ? fetchChildren(accessToken, block.path("id").asText())
                        : List.of();
                nodes.add(new BlockNode(block, children));
            }
            cursor = response.path("has_more").asBoolean(false)
                    ? response.path("next_cursor").asText(null)
                    : null;
        } while (cursor != null);
        return nodes;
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
