package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.support.StagedPromptsSupport;
import kr.moondeuk.api.support.TrackPromptsSupport;

// 트랙별 단계 프롬프트 묶음(DEV-630) — PROCESS 는 현행 파일 그대로, 나머지 트랙은 staged-track/*.st. 필터는 공통 규칙표에서
// 트랙과 충돌하는 규칙만 빼거나(제외) 충돌하는 부분만 고친 문구로 바꾼다(교체).
class TrackPromptDefaultsTest {

    private final TrackPromptDefaults defaults = TrackPromptsSupport.realDefaults();
    private final StagedPrompts current = StagedPromptsSupport.realDefaults().defaults();

    @Nested
    class 묶음 {

        @Test
        void PROCESS_묶음은_현행_개념_생성_프롬프트_파일과_같다() {
            // when
            KnowledgeTrackPrompts process = defaults.of(KnowledgeType.PROCESS);

            // then — 라우터 off·PROCESS 폴백이 현행과 같아지는 근거
            assertThat(process.conceptSystem()).isEqualTo(current.conceptSystem());
            assertThat(process.conceptUser()).isEqualTo(current.conceptUser());
            assertThat(process.generateUser()).isEqualTo(current.generateUser());
            assertThat(process.excludedFilterRules()).isEmpty();
            assertThat(process.filterRuleOverrides()).isEmpty();
        }

        @Test
        void 다섯_트랙_모두_묶음이_있다() {
            for (KnowledgeType type : KnowledgeType.values()) {
                KnowledgeTrackPrompts prompts = defaults.of(type);
                assertThat(prompts.conceptSystem()).as(type + " conceptSystem").isNotBlank();
                assertThat(prompts.conceptUser()).as(type + " conceptUser").isNotBlank();
                assertThat(prompts.generateUser()).as(type + " generateUser").isNotBlank();
            }
        }

        @Test
        void 모든_트랙_프롬프트가_자리표시자를_가진다() {
            for (KnowledgeType type : KnowledgeType.values()) {
                KnowledgeTrackPrompts prompts = defaults.of(type);
                assertThat(prompts.conceptUser()).as(type + " conceptUser").contains("{document}");
                assertThat(prompts.generateUser()).as(type + " generateUser")
                        .contains("{document}").contains("{concepts}").contains("{perConcept}");
            }
        }
    }

    @Nested
    class 개념_상한 {

        @Test
        void 기본과_트랙별_개념_프롬프트에_개수_상한_자리표시자가_없다() {
            // 청크당 개념 수는 모델이 정한다 — "최대 {max}개" 를 남기면 빈 치환으로 문구가 깨진다
            assertThat(current.conceptUser()).doesNotContain("{max}").doesNotContain("최대");
            for (KnowledgeType type : KnowledgeType.values()) {
                assertThat(defaults.of(type).conceptUser()).as(type + " conceptUser")
                        .doesNotContain("{max}").doesNotContain("최대");
            }
        }
    }

    @Nested
    class 필터_규칙 {

        @Test
        void 트랙별_필터_제외_규칙() {
            assertThat(defaults.of(KnowledgeType.QUANTITATIVE).excludedFilterRules()).isEqualTo(Set.of("Q1"));
            assertThat(defaults.of(KnowledgeType.SCENARIO).excludedFilterRules()).isEqualTo(Set.of("Q1"));
            assertThat(defaults.of(KnowledgeType.FACT).excludedFilterRules()).isEmpty();
            assertThat(defaults.of(KnowledgeType.RULE).excludedFilterRules()).isEmpty();
        }

        @Test
        void 계산_트랙은_Q4를_빼지_않고_예시_수치_부분만_뺀_문구로_바꾼다() {
            // when
            Map<String, String> overrides = defaults.of(KnowledgeType.QUANTITATIVE).filterRuleOverrides();

            // then — 비유 용어 금지(DEV-654)는 남기고 예시 수치 금지만 뺀다
            assertThat(overrides).containsOnlyKeys("Q4");
            assertThat(overrides.get("Q4")).startsWith("Q4. ").contains("비유").doesNotContain("예시의 수치");
            for (KnowledgeType type : Set.of(KnowledgeType.FACT, KnowledgeType.RULE, KnowledgeType.SCENARIO)) {
                assertThat(defaults.of(type).filterRuleOverrides()).as(type.name()).isEmpty();
            }
        }
    }

    @Nested
    class 트랙_문구 {

        @Test
        void 계산_상황_트랙_생성_프롬프트는_시스템_규칙보다_우선한다고_밝힌다() {
            assertThat(defaults.of(KnowledgeType.QUANTITATIVE).generateUser()).contains("이 지시가 우선");
            assertThat(defaults.of(KnowledgeType.SCENARIO).generateUser()).contains("이 지시가 우선");
            assertThat(defaults.of(KnowledgeType.FACT).generateUser()).doesNotContain("이 지시가 우선");
            assertThat(defaults.of(KnowledgeType.RULE).generateUser()).doesNotContain("이 지시가 우선");
        }

        @Test
        void FACT_개념_프롬프트는_단일_명사를_금지하지_않는다() {
            assertThat(defaults.of(KnowledgeType.FACT).conceptSystem()).doesNotContain("단일 명사");
        }

        @Test
        void FACT_개념_시스템_프롬프트는_대비되는_용어_묶음을_한_노드로_묶으라고_한다() {
            // 용어마다 노드 하나면 정리노트 한 줄이 문항 하나가 되고 대칭 문항이 같은 보기를 공유한다(2026-10-21 실측: 심리학 42문항)
            assertThat(defaults.of(KnowledgeType.FACT).conceptSystem())
                    .contains("서로 대비·구별해야 하는 용어 묶음").contains("노드 하나로 묶습니다");
        }

        @Test
        void FACT_개념_시스템_프롬프트는_용어마다_노드_하나를_강제하지_않는다() {
            assertThat(defaults.of(KnowledgeType.FACT).conceptSystem()).doesNotContain("용어 하나가 노드 하나입니다");
        }

        @Test
        void route_시스템_프롬프트가_VOCAB_유형을_설명한다() {
            assertThat(defaults.routeSystem()).contains("VOCAB").contains("단어").contains("뜻");
        }

        @Test
        void VOCAB_개념_프롬프트는_단어마다_노드_하나로_단어와_뜻을_뽑게_한다() {
            // LLM 폴백(파싱 실패 청크)은 개념 단계로 "단어: 뜻" 쌍을 받는다 — FACT 처럼 용어 묶음을 한 노드로 묶으면 쌍이 깨진다
            KnowledgeTrackPrompts vocab = defaults.of(KnowledgeType.VOCAB);
            assertThat(vocab.conceptSystem()).contains("단어 하나가 노드 하나").doesNotContain("노드 하나로 묶습니다");
            assertThat(vocab.conceptUser()).contains("{document}");
        }

        @Test
        void route_사용자_프롬프트는_문서_자리표시자를_가진다() {
            assertThat(defaults.routeUser()).contains("{document}");
            assertThat(defaults.routeSystem()).contains("FACT").contains("PROCESS").contains("RULE")
                    .contains("QUANTITATIVE").contains("SCENARIO");
        }
    }
}
