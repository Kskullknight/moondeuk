package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.LearningRecord;
import kr.moondeuk.api.review.generation.application.staged.PromptText;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * DEV-634 재생성 생성 프롬프트 suffix — 트랙 생성 사용자 프롬프트 뒤에 붙는다(순수 정적).
 *
 * <p>약점 묶음은 학습 기록(틀린 문항·정답·고른 보기), 정상 묶음은 이전 문항 목록을 싣는다. 줄 머리의 [n] 은 묶음 안 개념 번호
 * (생성 프롬프트 {concepts} 의 [n] 과 같다)이고 개념명을 함께 적어 번호가 어긋나도 모델이 이름으로 맞춘다.
 * 기록·이전 문항은 묶음 개념 이름으로 고른다 — 묶음 밖 개념의 기록은 싣지 않는다.
 * suffix 는 자리표시자를 미리 치환해 두고, 생성 단계가 나머지({document}·{concepts}·{perConcept})를 채운다.
 */
public final class RegenerationPromptBuilder {

    public static final String LEARNING_RECORD_HEADER = "[학습 기록 — 이 학습자가 틀린 문항]";
    public static final String PREVIOUS_QUESTIONS_HEADER = "[이전 문항 — 같은 문구를 다시 쓰지 마세요]";
    static final String UNKNOWN_CHOICE = "(모르겠어요)";
    static final String NONE = "(없음)";

    private RegenerationPromptBuilder() {
    }

    /** {learningRecord} ← "[n] 개념명 — 이전 문항: "…" / 정답: "…" / 학습자가 고른 보기: "…"" 줄들(고른 보기가 없으면 (모르겠어요)). */
    public static String weakSuffix(String template, List<Concept> bundle, List<LearningRecord> records) {
        List<String> lines = new ArrayList<>();
        for (Concept concept : bundle) {
            for (LearningRecord record : records) {
                if (!concept.name().equals(record.conceptName())) {
                    continue;
                }
                String selected = record.selectedChoice() == null ? UNKNOWN_CHOICE : quote(record.selectedChoice());
                lines.add("[%d] %s — 이전 문항: %s / 정답: %s / 학습자가 고른 보기: %s".formatted(concept.index(),
                        concept.name(), quote(record.previousQuestion()), quote(record.correctAnswer()), selected));
            }
        }
        return PromptText.render(template, Map.of("learningRecord", join(lines)));
    }

    /** {previousQuestions} ← "[n] 개념명 — 이전 문항: "q1" / "q2"" 줄들. previousQuestions 는 개념명 → 질문들. */
    public static String normalSuffix(String template, List<Concept> bundle, Map<String, List<String>> previousQuestions) {
        List<String> lines = new ArrayList<>();
        for (Concept concept : bundle) {
            List<String> questions = previousQuestions.getOrDefault(concept.name(), List.of());
            if (questions.isEmpty()) {
                continue;
            }
            lines.add("[%d] %s — 이전 문항: %s".formatted(concept.index(), concept.name(),
                    String.join(" / ", questions.stream().map(RegenerationPromptBuilder::quote).toList())));
        }
        return PromptText.render(template, Map.of("previousQuestions", join(lines)));
    }

    /** 생성 사용자 프롬프트(generateUser) 뒤에만 빈 줄 하나를 두고 suffix 를 붙인 사본. */
    public static StagedPrompts withGenerateSuffix(StagedPrompts base, String renderedSuffix) {
        return new StagedPrompts(base.transcribeSystem(), base.transcribeUser(), base.conceptSystem(),
                base.conceptUser(), base.generateSystem(), base.generateUser() + "\n\n" + renderedSuffix,
                base.filterSystem(), base.filterUser());
    }

    private static String join(List<String> lines) {
        return lines.isEmpty() ? NONE : String.join("\n", lines);
    }

    private static String quote(String text) {
        return "\"" + (text == null ? "" : text) + "\"";
    }
}
