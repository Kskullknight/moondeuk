package kr.moondeuk.api.connection.infrastructure.notion;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 프로덕션 RestClient 빈이 노션 API 버전 헤더를 실제로 실어 보내는지 검증한다.
 *
 * <p>RestClientNotionApiClientTest는 RestClient를 손으로 다시 조립하므로 NotionConfig가
 * 헤더를 빠뜨려도 통과한다. 그 공백을 이 테스트가 메운다.
 */
class NotionConfigTest {

    HeaderRecordingServer server;

    @BeforeEach
    void setUp() throws IOException {
        server = new HeaderRecordingServer();
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    @Nested
    class 노션_RestClient_빈 {

        @Test
        void 모든_요청에_현재_노션_API_버전_헤더를_실어_보낸다() {
            // given
            RestClient restClient = new NotionConfig().notionRestClient(properties(null));

            // when
            restClient.get().uri("/v1/anything").retrieve().body(String.class);

            // then
            assertThat(server.recordedNotionVersions()).containsExactly("2026-03-11");
        }

        @Test
        void 설정으로_주입한_버전이_있으면_그_값을_보낸다() {
            // given - 장애 시 NOTION_API_VERSION 환경변수로 구버전 롤백이 가능해야 한다
            RestClient restClient = new NotionConfig().notionRestClient(properties("2025-09-03"));

            // when
            restClient.get().uri("/v1/anything").retrieve().body(String.class);

            // then
            assertThat(server.recordedNotionVersions()).containsExactly("2025-09-03");
        }
    }

    private NotionProperties properties(String apiVersion) {
        return new NotionProperties(
                "client-id", "client-secret", "https://api.moondeuk.kr/api/connections/notion/callback",
                apiVersion, server.baseUrl(), null, Duration.ofMinutes(10), "test-secret-key-32bytes-minimum!!",
                null);
    }

    // 요청 헤더를 기록하는 최소 스텁 — support.FakeNotionServer는 헤더를 남기지 않는다
    static class HeaderRecordingServer {

        private final HttpServer httpServer;
        private final List<String> notionVersions = new ArrayList<>();

        HeaderRecordingServer() throws IOException {
            httpServer = HttpServer.create(new InetSocketAddress(0), 0);
            httpServer.createContext("/", exchange -> {
                synchronized (notionVersions) {
                    notionVersions.add(exchange.getRequestHeaders().getFirst("Notion-Version"));
                }
                byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            httpServer.start();
        }

        List<String> recordedNotionVersions() {
            synchronized (notionVersions) {
                return List.copyOf(notionVersions);
            }
        }

        String baseUrl() {
            return "http://localhost:" + httpServer.getAddress().getPort();
        }

        void stop() {
            httpServer.stop(0);
        }
    }
}
