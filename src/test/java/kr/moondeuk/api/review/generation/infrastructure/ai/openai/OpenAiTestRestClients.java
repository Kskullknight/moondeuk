package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

// 테스트에서 운영과 같은 OpenAiConfig 조립(풀 → Apache HttpClient → RestClient)으로 클라이언트를 만든다.
// 기본 RestClient 빌더를 쓰면 Apache 자동 재시도가 켜져 429 재시도 검증이 가려진다. 만든 클라이언트는 closeAll() 로 닫아
// 유휴 연결 정리 스레드를 멈춘다.
final class OpenAiTestRestClients {

    private static final List<CloseableHttpClient> OPEN = new CopyOnWriteArrayList<>();

    private OpenAiTestRestClients() {
    }

    static RestClient create(OpenAiProperties properties) {
        OpenAiConfig config = new OpenAiConfig();
        CloseableHttpClient http = config.openAiHttpClient(
                config.openAiConnectionManager(properties, properties.maxConnections()), properties,
                new SimpleMeterRegistry());
        OPEN.add(http);
        return config.openAiRestClient(http, properties);
    }

    static void closeAll() throws IOException {
        for (CloseableHttpClient http : OPEN) {
            http.close();
        }
        OPEN.clear();
    }
}
