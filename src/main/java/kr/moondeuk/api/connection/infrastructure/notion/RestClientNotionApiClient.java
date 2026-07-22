package kr.moondeuk.api.connection.infrastructure.notion;

import tools.jackson.databind.JsonNode;
import kr.moondeuk.api.connection.domain.NotionObjectType;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;

@Component
public class RestClientNotionApiClient implements NotionApiClient {

    private final RestClient restClient;
    private final NotionProperties properties;
    private final NotionBlockMarkdownConverter converter = new NotionBlockMarkdownConverter();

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
        return toNodes(accessToken, results);
    }

    @Override
    public List<NotionPageNode> searchPagesByQuery(String accessToken, String query) {
        JsonNode response = search(accessToken, query, null);
        List<JsonNode> results = new ArrayList<>();
        response.path("results").forEach(results::add);
        return toNodes(accessToken, results);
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
                    throw new NotionUnauthorizedException();
                })
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    throw new NotionApiException("노션 검색에 실패했습니다: " + res.getStatusCode());
                })
                .body(JsonNode.class));
    }

    // 2025-09-03 파싱 규칙: page는 그대로, data_source는 소속 database 하나로 dedupe한다
    private List<NotionPageNode> toNodes(String accessToken, List<JsonNode> results) {
        List<NotionPageNode> nodes = new ArrayList<>();
        Set<String> seenDatabases = new HashSet<>();
        for (JsonNode result : results) {
            String object = result.path("object").asText();
            if (object.equals("page")) {
                nodes.add(new NotionPageNode(
                        result.path("id").asText(),
                        mapPageParent(result.path("parent")),
                        NotionObjectType.PAGE,
                        pageTitle(result),
                        emojiIcon(result.path("icon"))));
            } else if (object.equals("data_source")) {
                String databaseId = result.path("parent").path("database_id").asText(null);
                if (databaseId == null || !seenDatabases.add(databaseId)) {
                    continue;
                }
                nodes.add(new NotionPageNode(
                        databaseId,
                        fetchDatabaseParent(accessToken, databaseId),
                        NotionObjectType.DATABASE,
                        joinPlainText(result.path("title")),
                        emojiIcon(result.path("icon"))));
            }
        }
        return nodes;
    }

    private String emojiIcon(JsonNode icon) {
        return icon.path("type").asText().equals("emoji") ? icon.path("emoji").asText(null) : null;
    }

    private String mapPageParent(JsonNode parent) {
        return switch (parent.path("type").asText()) {
            case "page_id" -> parent.path("page_id").asText(null);
            // data_source 소속 페이지는 같은 parent 객체에 함께 오는 database_id를 부모로 삼는다
            case "data_source_id" -> parent.path("database_id").asText(null);
            default -> null;
        };
    }

    private String fetchDatabaseParent(String accessToken, String databaseId) {
        JsonNode response = call(() -> restClient.get()
                .uri("/v1/databases/" + databaseId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .retrieve()
                .onStatus(status -> status.value() == 401, (req, res) -> {
                    throw new NotionUnauthorizedException();
                })
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    throw new NotionApiException("노션 database 조회에 실패했습니다: " + res.getStatusCode());
                })
                .body(JsonNode.class));

        JsonNode parent = response.path("parent");
        return parent.path("type").asText().equals("page_id")
                ? parent.path("page_id").asText(null)
                : null;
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
                        throw new NotionUnauthorizedException();
                    })
                    .onStatus(HttpStatusCode::isError, (req, res) -> {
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
