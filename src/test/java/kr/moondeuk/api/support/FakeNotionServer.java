package kr.moondeuk.api.support;

import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

// 큐에 넣은 응답을 우선 소비하고, 없으면 경로별 기본 응답을 준다
public class FakeNotionServer {

    static final String DEFAULT_TOKEN_RESPONSE = """
            {
              "access_token": "notion-token-1",
              "workspace_id": "ws-int-1",
              "workspace_name": "통합 워크스페이스",
              "bot_id": "bot-int-1"
            }
            """;
    static final String DEFAULT_SEARCH_RESPONSE = """
            {
              "results": [
                {
                  "object": "page", "id": "root-1",
                  "icon": {"type": "emoji", "emoji": "📄"},
                  "parent": {"type": "workspace", "workspace": true},
                  "properties": {"Name": {"type": "title", "title": [{"plain_text": "루트 페이지"}]}}
                },
                {
                  "object": "page", "id": "child-1",
                  "parent": {"type": "page_id", "page_id": "root-1"},
                  "properties": {"Name": {"type": "title", "title": [{"plain_text": "자식 페이지"}]}}
                },
                {
                  "object": "page", "id": "grandchild-1",
                  "parent": {"type": "page_id", "page_id": "child-1"},
                  "properties": {"Name": {"type": "title", "title": [{"plain_text": "손자 페이지"}]}}
                }
              ],
              "has_more": false,
              "next_cursor": null
            }
            """;
    static final String DEFAULT_MARKDOWN_RESPONSE = """
            {
              "object": "page_markdown",
              "id": "page-1",
              "markdown": "통합 테스트 본문",
              "truncated": false,
              "unknown_block_ids": []
            }
            """;

    private final HttpServer httpServer;
    private final Map<String, Deque<Response>> queued = new HashMap<>();

    record Response(int status, String body) {
    }

    public FakeNotionServer() {
        try {
            httpServer = HttpServer.create(new InetSocketAddress(0), 0);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        httpServer.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            exchange.getRequestBody().readAllBytes();
            Response response = respond(path);
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        httpServer.start();
    }

    private synchronized Response respond(String path) {
        Deque<Response> queue = queued.get(path);
        if (queue != null && !queue.isEmpty()) {
            return queue.poll();
        }
        if (path.equals("/v1/oauth/token")) {
            return new Response(200, DEFAULT_TOKEN_RESPONSE);
        }
        if (path.equals("/v1/search")) {
            return new Response(200, DEFAULT_SEARCH_RESPONSE);
        }
        if (path.startsWith("/v1/pages/") && path.endsWith("/markdown")) {
            return new Response(200, DEFAULT_MARKDOWN_RESPONSE);
        }
        // 404 기본값이면 데이터소스 확장이 "접근 불가 스킵" 경로를 타므로 빈 목록을 기본으로 준다
        if (path.startsWith("/v1/data_sources/") && path.endsWith("/query")) {
            return new Response(200, "{\"results\": [], \"has_more\": false, \"next_cursor\": null}");
        }
        return new Response(404, "{\"code\":\"object_not_found\"}");
    }

    public synchronized void enqueueError(String path, int status, String body) {
        queued.computeIfAbsent(path, k -> new ArrayDeque<>()).add(new Response(status, body));
    }

    public synchronized void reset() {
        queued.clear();
    }

    public String baseUrl() {
        return "http://localhost:" + httpServer.getAddress().getPort();
    }

    public void stop() {
        httpServer.stop(0);
    }
}
