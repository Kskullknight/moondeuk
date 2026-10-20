package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

// 단계 파이프라인 프롬프트 자리표시자 — StringTemplate 을 쓰지 않는 단순 치환. 사용자가 textarea 로 자유 편집한 프롬프트라
// JSON 예시 같은 중괄호가 섞여도 깨지지 않아야 하고, 자리표시자를 지워도 호출은 그대로 나가야 한다.
class PromptTextTest {

    @Nested
    class 치환 {

        @Test
        void 정해진_키만_치환하고_나머지_중괄호는_보존한다() {
            // given
            String template = "A {document} B {json} {document}";

            // when
            String rendered = PromptText.render(template, Map.of("document", "X"));

            // then — 같은 키의 모든 등장이 바뀌고, 모르는 {json} 은 그대로
            assertThat(rendered).isEqualTo("A X B {json} X");
        }

        @Test
        void 값이_null_이면_빈_문자열로_치환한다() {
            // given
            Map<String, String> values = new HashMap<>();
            values.put("n", null);

            // when
            String rendered = PromptText.render("[{n}]", values);

            // then
            assertThat(rendered).isEqualTo("[]");
        }

        @Test
        void 치환할_자리표시자가_없어도_원문_그대로_돌려준다() {
            // given — 사용자가 프롬프트에서 {n} 을 지운 경우
            String template = "고정 문장";

            // when
            String rendered = PromptText.render(template, Map.of("n", "5"));

            // then
            assertThat(rendered).isEqualTo("고정 문장");
        }

        @Test
        void template_이_null_이면_빈_문자열() {
            // given & when
            String rendered = PromptText.render(null, Map.of());

            // then
            assertThat(rendered).isEmpty();
        }
    }
}
