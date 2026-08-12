package kr.moondeuk.api.review.generation.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;

import kr.moondeuk.api.support.StackedSummaryPrompts;

import org.junit.jupiter.api.Test;

class StackedSummaryPromptProviderTest {

    private final StackedSummaryPromptProvider provider = StackedSummaryPrompts.realProvider();

    @Test
    void 시스템_프롬프트는_목표_길이_압축과_개념_우선_보존을_지시한다() {
        String prompt = provider.systemPrompt();

        assertThat(prompt).contains("개념");
        assertThat(prompt).contains("목표 길이");
    }

    @Test
    void 첫_단계_프롬프트는_청크_하나와_목표_길이를_포함한다() {
        // 세그먼트 시작은 단독 요약 — 두 청크를 붙여 요약하지 않는다
        String prompt = provider.firstUserPrompt("청크A 내용", 1500);

        assertThat(prompt).contains("청크A 내용");
        assertThat(prompt).contains("1500자");
    }

    @Test
    void 롤링_프롬프트는_기존_요약과_새_청크를_구분하고_목표_길이를_포함한다() {
        String prompt = provider.rollingUserPrompt("지금까지의 요약", "새 청크", 2000);

        assertThat(prompt).contains("지금까지의 요약").contains("새 청크");
        // 요약이 새 청크보다 앞에 와야 한다 — 문서 순서 보존
        assertThat(prompt.indexOf("지금까지의 요약")).isLessThan(prompt.indexOf("새 청크"));
        assertThat(prompt).contains("2000자");
    }

    @Test
    void 배분_프롬프트는_예산과_세그먼트_요약을_번호와_함께_포함한다() {
        String prompt = provider.allocateUserPrompt(java.util.List.of("요약 하나", "요약 둘"), 30);

        assertThat(prompt).contains("30").contains("[세그먼트 1]").contains("요약 하나")
                .contains("[세그먼트 2]").contains("요약 둘");
    }

    @Test
    void 생성_맥락은_전체_세그먼트_개요와_현재_세그먼트_번호를_포함한다() {
        String context = provider.generationContext(java.util.List.of("요약 하나", "요약 둘"), 2);

        assertThat(context).contains("[세그먼트 1]").contains("요약 하나")
                .contains("[세그먼트 2]").contains("요약 둘");
        assertThat(context).contains("세그먼트 2"); // 현재 세그먼트 표시
        assertThat(context).contains("참고");       // 출제 대상이 아니라 맥락용임을 명시
    }

    @Test
    void 키워드_지시문은_키워드_목록과_문항_수를_포함한다() {
        String instruction = provider.keywordInstruction(java.util.List.of("가상 메모리", "페이지 폴트"));

        assertThat(instruction).contains("가상 메모리").contains("페이지 폴트").contains("2문제");
    }

    @Test
    void 재압축_프롬프트는_요약_본문을_포함하고_압축_강화를_지시한다() {
        String prompt = provider.compressUserPrompt("긴 요약");

        assertThat(prompt).contains("긴 요약");
        assertThat(prompt).contains("압축");
    }
}
