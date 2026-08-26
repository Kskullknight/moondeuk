package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TitanEmbeddingClientTest {

    // Bedrock 호출 없이 embedAll의 순서·실패 전파만 본다 — embed를 텍스트 길이 벡터로 흉내낸다
    private static TitanEmbeddingClient client(List<String> calls) {
        return new TitanEmbeddingClient(null, "test-model", new SyncTaskExecutor(),
                new kr.moondeuk.api.review.generation.infrastructure.ai.BedrockConcurrencyLimiter(8)) {
            @Override
            public float[] embed(String text) {
                calls.add(text);
                if (text.startsWith("실패")) {
                    throw new BedrockApiException("THROTTLED", 429, null);
                }
                return new float[]{text.length()};
            }
        };
    }

    @Nested
    class 배치_임베딩 {

        @Test
        void embedAll은_입력_순서를_보존한다() {
            // given
            List<String> calls = new CopyOnWriteArrayList<>();

            // when
            List<float[]> vectors = client(calls).embedAll(List.of("a", "bb", "ccc"));

            // then
            assertThat(vectors).extracting(v -> v[0]).containsExactly(1f, 2f, 3f);
            assertThat(calls).containsExactlyInAnyOrder("a", "bb", "ccc");
        }

        @Test
        void 하나가_실패하면_원인_예외가_그대로_전파된다() {
            // when & then — CompletionException으로 감싸지 않고 BedrockApiException이 나온다
            assertThatThrownBy(() -> client(new CopyOnWriteArrayList<>()).embedAll(List.of("a", "실패", "c")))
                    .isInstanceOf(BedrockApiException.class);
        }

        @Test
        void 빈_목록은_빈_결과다() {
            // when
            List<float[]> vectors = client(new CopyOnWriteArrayList<>()).embedAll(List.of());

            // then
            assertThat(vectors).isEmpty();
        }
    }

    @Nested
    class 인터페이스_기본_구현 {

        @Test
        void 람다_구현체도_embedAll을_순차로_수행한다() {
            // given — ApiTestConfig의 fake처럼 embed만 구현한 람다
            EmbeddingClient lambda = text -> new float[]{text.length()};

            // when
            List<float[]> vectors = lambda.embedAll(List.of("x", "yy"));

            // then
            assertThat(vectors).extracting(v -> v[0]).containsExactly(1f, 2f);
        }
    }
}
