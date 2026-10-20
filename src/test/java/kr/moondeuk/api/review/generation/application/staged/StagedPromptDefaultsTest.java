package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.support.StagedPromptsSupport;

// 단계 파이프라인 기본 프롬프트 6종 — 콘솔이 textarea 초기값으로 받아 편집한다. 요청에서 비운 항목만 기본으로 채운다.
class StagedPromptDefaultsTest {

    private final StagedPromptDefaults defaults = StagedPromptsSupport.realDefaults();

    @Nested
    class 기본값 {

        @Test
        void 기본_프롬프트_6종을_클래스패스에서_읽는다() {
            // given & when
            StagedPrompts prompts = defaults.defaults();

            // then — 전사는 운영 템플릿, 개념은 그룹 추출 템플릿, 생성 시스템은 운영 v4, 생성·필터 사용자 프롬프트는 신규 .st
            assertThat(prompts.transcribeSystem()).contains("전사 도우미").contains("page 는 첨부한 PDF 안에서").contains("건너뛰지 말고");
            assertThat(prompts.transcribeUser()).contains("{n}");
            assertThat(prompts.conceptUser()).contains("{document}").contains("{max}");
            assertThat(prompts.generateSystem()).isNotBlank();
            assertThat(prompts.generateUser()).contains("{document}").contains("{concepts}").contains("{perConcept}");
            assertThat(prompts.filterUser()).contains("{document}").contains("{concepts}").contains("{quizzes}")
                    .contains("keep");
            // 개념·필터 시스템 프롬프트 기본값은 JSON 전용 공용 문구(cluster-extract-system.st)
            assertThat(prompts.conceptSystem()).contains("JSON");
            assertThat(prompts.filterSystem()).contains("JSON");
        }

        @Test
        void 빈_항목만_기본값으로_채운다() {
            // given — 요청이 일부만 채운 프롬프트(빈 문자열·null·공백은 비운 것으로 본다)
            StagedPrompts d = defaults.defaults();
            StagedPrompts partial = new StagedPrompts("S", "", null, null, "G", " ", null, null);

            // when
            StagedPrompts filled = partial.withDefaults(d);

            // then
            assertThat(filled.transcribeSystem()).isEqualTo("S");
            assertThat(filled.transcribeUser()).isEqualTo(d.transcribeUser());
            assertThat(filled.conceptUser()).isEqualTo(d.conceptUser());
            assertThat(filled.generateSystem()).isEqualTo("G");
            assertThat(filled.generateUser()).isEqualTo(d.generateUser());
            assertThat(filled.filterUser()).isEqualTo(d.filterUser());
            assertThat(filled.conceptSystem()).isEqualTo(d.conceptSystem());
            assertThat(filled.filterSystem()).isEqualTo(d.filterSystem());
        }
    }

    @Nested
    class 안내 {

        @Test
        void 자리표시자_목록을_프롬프트_키마다_돌려준다() {
            // given & when
            var placeholders = defaults.placeholders();

            // then
            assertThat(placeholders.get("filterUser")).containsExactly("document", "concepts", "quizzes");
            assertThat(placeholders.get("generateUser")).containsExactly("document", "concepts", "perConcept");
            assertThat(placeholders.get("transcribeUser")).containsExactly("n");
            assertThat(placeholders.get("transcribeSystem")).isEmpty();
            assertThat(placeholders.get("conceptSystem")).isEmpty();
            assertThat(placeholders.get("filterSystem")).isEmpty();
            assertThat(placeholders).containsKeys("transcribeSystem", "transcribeUser", "conceptSystem", "conceptUser",
                    "generateSystem", "generateUser", "filterSystem", "filterUser");
        }

        @Test
        void 개념은_지식_노드_지시문_필터_시스템은_JSON_전용_문구다() {
            // given & when
            StagedPrompts prompts = defaults.defaults();

            // then — 개념은 이 파이프라인 응답 형식(learningGoal·concepts)에 맞춘 지식 노드 지시문, 필터 시스템은 공용 JSON 전용 문구
            assertThat(prompts.conceptSystem()).contains("지식 노드").contains("learningGoal").contains("concepts");
            assertThat(prompts.conceptUser()).contains("{max}").contains("{document}").contains("concepts 를 빈 배열");
            assertThat(prompts.filterSystem()).contains("JSON");
        }

        @Test
        void 생성은_v5_시스템과_근거_원문_지시_필터는_완화된_규칙표다() {
            // given & when
            StagedPrompts prompts = defaults.defaults();

            // then
            assertThat(prompts.generateSystem()).contains("1번 보기에 정답을 쓴다").doesNotContain("\"~것\", \"~함\"");
            assertThat(prompts.generateUser()).contains("evidence");
            assertThat(prompts.filterUser()).contains("[규칙표 — ID 와 규칙]").contains("X2.").contains("{quizzes}");
        }
    }
}
