package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
        return client(calls, new SimpleMeterRegistry());
    }

    private static TitanEmbeddingClient client(List<String> calls, SimpleMeterRegistry registry) {
        return new TitanEmbeddingClient(null, "test-model", new SyncTaskExecutor(),
                new kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingConcurrencyLimiter(8), registry) {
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

        // LLM 리미터 자리 대기와 Titan 호출 자체를 나눠 잰다(DEV-695) — 임베딩이 LLM 호출 뒤에 줄을 서는지 보려고
        @Test
        void 문장마다_리미터_대기와_호출_시간을_나눠_남긴다() {
            // given
            SimpleMeterRegistry registry = new SimpleMeterRegistry();

            // when
            client(new CopyOnWriteArrayList<>(), registry).embedAll(List.of("a", "bb", "ccc"));

            // then
            assertThat(registry.get("quiz.generation.embedding").tag("part", "wait").timer().count()).isEqualTo(3);
            assertThat(registry.get("quiz.generation.embedding").tag("part", "call").timer().count()).isEqualTo(3);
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
    class 입력_토큰_상한 {

        // Titan Text Embeddings V2 입력 한도(고정)
        private static final int TITAN_MAX_TOKENS = 8192;
        // 한국어 최악 토크나이저 계수 — 운영 로그(DEV-538): 6,000자 마크다운 섹션 = 8,411토큰 ≈ 1.40토큰/자.
        // 마진 위해 방어적으로 2.0토큰/자로 잡는다.
        private static final double WORST_CASE_TOKENS_PER_CHAR = 2.0;

        @Test
        void 긴_한국어_청크는_토큰_한도_안으로_잘린다() {
            // given — 운영 실패 재현: 마크다운 섹션 상한(6,000자)만큼의 한글
            String korean = "가".repeat(6000);

            // when
            String capped = TitanEmbeddingClient.capForTitanInput(korean);

            // then — 잘린 입력의 최악 토큰 수가 Titan 한도를 넘지 않는다
            long worstCaseTokens = Math.round(capped.length() * WORST_CASE_TOKENS_PER_CHAR);
            assertThat(worstCaseTokens).isLessThanOrEqualTo(TITAN_MAX_TOKENS);
        }

        @Test
        void 한도_안의_입력은_그대로_둔다() {
            // given
            String text = "짧은 노트";

            // when & then
            assertThat(TitanEmbeddingClient.capForTitanInput(text)).isEqualTo(text);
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
