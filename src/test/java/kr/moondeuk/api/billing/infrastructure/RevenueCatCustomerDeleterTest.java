package kr.moondeuk.api.billing.infrastructure;

import com.sun.net.httpserver.HttpServer;
import kr.moondeuk.api.billing.application.BillingProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class RevenueCatCustomerDeleterTest {

    static HttpServer server;
    static String baseUrl;
    static AtomicReference<String> requestPath = new AtomicReference<>();
    static AtomicReference<String> authHeader = new AtomicReference<>();
    static AtomicInteger responseStatus = new AtomicInteger(200);
    static AtomicInteger requestCount = new AtomicInteger(0);

    @BeforeAll
    static void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/subscribers/", exchange -> {
            requestCount.incrementAndGet();
            requestPath.set(exchange.getRequestURI().getPath());
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.sendResponseHeaders(responseStatus.get(), -1);
            exchange.close();
        });
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stopServer() {
        server.stop(0);
    }

    @BeforeEach
    void reset() {
        requestPath.set(null);
        authHeader.set(null);
        responseStatus.set(200);
        requestCount.set(0);
    }

    private static RevenueCatCustomerDeleter deleter(String secretApiKey) {
        return new RevenueCatCustomerDeleter(new BillingProperties(
                new BillingProperties.RevenueCatProperties("webhook-token", secretApiKey),
                new BillingProperties.SubscriptionProperties(10),
                new BillingProperties.CreditPackProperties("moondeuk_credit_10", 10)), baseUrl);
    }

    @Test
    @DisplayName("고객 삭제 — Secret key를 Bearer로 실어 subscribers DELETE를 호출한다")
    void delete_callsSubscribersApi() {
        deleter("sk-test").deleteQuietly("member-1");

        assertThat(requestPath.get()).isEqualTo("/v1/subscribers/member-1");
        assertThat(authHeader.get()).isEqualTo("Bearer sk-test");
    }

    @Test
    @DisplayName("Secret key 미설정 — 호출 없이 조용히 무동작한다")
    void delete_withoutKey_noop() {
        deleter(null).deleteQuietly("member-1");
        deleter(" ").deleteQuietly("member-1");

        assertThat(requestCount.get()).isZero();
    }

    @Test
    @DisplayName("404(결제 이력 없는 회원) — 지울 것이 없으므로 예외 없이 넘어간다")
    void delete_notFound_isQuiet() {
        responseStatus.set(404);

        assertThatCode(() -> deleter("sk-test").deleteQuietly("member-1"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("서버 오류 — purge 본 흐름을 막지 않도록 예외를 삼킨다")
    void delete_serverError_isQuiet() {
        responseStatus.set(500);

        assertThatCode(() -> deleter("sk-test").deleteQuietly("member-1"))
                .doesNotThrowAnyException();
    }
}
