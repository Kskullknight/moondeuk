package kr.moondeuk.api.review.generation.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.support.ClusterPrompts;

class ClusterPromptProviderTest {

    private final ClusterPromptProvider provider = ClusterPrompts.realProvider();

    @Test
    void 추출_시스템_프롬프트는_JSON_형식만_답하도록_지시한다() {
        assertThat(provider.extractSystemPrompt()).contains("JSON");
    }

    @Test
    void 추출_사용자_프롬프트는_문서와_두_필드_설명을_포함한다() {
        String prompt = provider.extractUserPrompt("문서 본문 ABC");
        assertThat(prompt).contains("문서 본문 ABC").contains("learningGoal").contains("concepts")
                .contains("개념명: 한 줄 정의");
    }

    @Test
    void 생성_지시문은_학습_목표를_주입하고_정확히_count문항을_요구한다() {
        String instruction = provider.generationInstruction("이 자료의 학습 목표", 2);
        assertThat(instruction).contains("이 자료의 학습 목표").contains("2개만").contains("지엽");
    }

    @Test
    void 학습_목표_요약_시스템_프롬프트는_평문을_요구하고_JSON을_금한다() {
        assertThat(provider.goalSystemPrompt()).contains("평문").contains("JSON");
        assertThat(provider.goalUserPrompt("본문 XYZ")).contains("본문 XYZ").contains("500자");
    }

    @Test
    void 학습_목표가_없으면_주입_없는_지시문이다() {
        String instruction = provider.generationInstruction(null, 1);
        assertThat(instruction).contains("1개만").contains("지엽").doesNotContain("학습 목표");
    }
}
