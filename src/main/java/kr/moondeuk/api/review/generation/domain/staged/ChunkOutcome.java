package kr.moondeuk.api.review.generation.domain.staged;

import java.util.ArrayList;
import java.util.List;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;

// 청크 하나의 단계 결과 — 개념 → 생성 → 필터 순으로 채워진다. 실패하면 stage(실패 단계)·error 를 남기고 그때까지의 산출물은 유지한다
// (어디까지 갔는지 들여다보는 게 실험 목적). index 는 1-base 청크 번호, verdicts 의 quiz 는 generated 의 1-base 위치.
// title 은 개념 단계가 지은 청크 제목(topic.title, DEV-627) — 응답에 없으면 빈 문자열, 개념 단계 전이면 null.
// knowledgeType·routeReason 은 route 단계가 고른 지식 유형과 사유(DEV-630) — 라우터 off 면 둘 다 null, 폴백이면 PROCESS 와 폴백 사유.
public record ChunkOutcome(
        int index,
        ChunkStatus status,
        String stage,
        String error,
        String title,
        String learningGoal,
        List<Concept> concepts,
        List<GeneratedQuiz> generated,
        int dropped,
        List<FilterVerdict> verdicts,
        List<LlmCallRecord> calls,
        long durationMs,
        KnowledgeType knowledgeType,
        String routeReason,
        List<VocabEntry> vocab
) {

    // VOCAB 이 아닌 청크 — 단어 항목 없음
    public ChunkOutcome(int index, ChunkStatus status, String stage, String error, String title, String learningGoal,
                        List<Concept> concepts, List<GeneratedQuiz> generated, int dropped, List<FilterVerdict> verdicts,
                        List<LlmCallRecord> calls, long durationMs, KnowledgeType knowledgeType, String routeReason) {
        this(index, status, stage, error, title, learningGoal, concepts, generated, dropped, verdicts, calls, durationMs,
                knowledgeType, routeReason, List.of());
    }

    // 라우터 off — 지식 유형·분류 사유 없음
    public ChunkOutcome(int index, ChunkStatus status, String stage, String error, String title, String learningGoal,
                        List<Concept> concepts, List<GeneratedQuiz> generated, int dropped, List<FilterVerdict> verdicts,
                        List<LlmCallRecord> calls, long durationMs) {
        this(index, status, stage, error, title, learningGoal, concepts, generated, dropped, verdicts, calls, durationMs,
                null, null);
    }

    public enum ChunkStatus { RUNNING, COMPLETED, FAILED, SKIPPED }

    // 청크 안 개념 — index 는 청크 안 1-base 번호(프롬프트의 [n])
    public record Concept(int index, String name, String definition) {
    }

    // 정제를 통과한 생성 문항 — conceptIndex 는 개념 범위 밖이면 null(문항은 버리지 않는다), negative 는 모델 표기.
    // evidence 는 모델이 옮긴 근거 원문, pages 는 그 근거가 있는 쪽수(EvidenceLocator — 못 찾으면 청크 전체 쪽수),
    // evidenceMatched 는 근거를 청크 원문에서 찾았는지. 쪽수 정보가 없는 자료(md·txt)면 pages 는 빈 목록
    public record GeneratedQuiz(String question, String answer, List<String> choices, Integer conceptIndex,
                                boolean negative, String evidence, List<Integer> pages, boolean evidenceMatched) {
        public GeneratedQuiz {
            choices = choices == null ? List.of() : List.copyOf(choices);
            evidence = evidence == null ? "" : evidence;
            pages = pages == null ? List.of() : List.copyOf(pages);
        }

        public GeneratedQuiz(String question, String answer, List<String> choices, Integer conceptIndex,
                             boolean negative) {
            this(question, answer, choices, conceptIndex, negative, "", List.of(), false);
        }

        public GeneratedQuiz located(EvidenceLocator.Location location) {
            return new GeneratedQuiz(question, answer, choices, conceptIndex, negative, evidence, location.pages(),
                    location.matched());
        }
    }

    // 필터 판정 — quiz 는 generated 의 1-base 위치, 응답에 없던 문항은 keep=true·"판정 누락"(fail-open). score 는 모델 점수(0~100,
    // 없으면 null). keep=false 의 사유는 셋 중 하나: 모델 탈락(overflow·unmatched 둘 다 false), overflow(필터는 통과했지만 개념당
    // 유지 상한 keepPerConcept 에 밀림), unmatched(필터는 통과했지만 근거를 청크 원문에서 못 찾아 채택 전에 제외 — DEV-652).
    // overflow·unmatched 는 reason 에 모델 사유를 그대로 둔다
    public record FilterVerdict(int quiz, boolean keep, String reason, Integer score, boolean overflow,
                                boolean unmatched) {

        public FilterVerdict(int quiz, boolean keep, String reason, Integer score) {
            this(quiz, keep, reason, score, false, false);
        }

        public FilterVerdict(int quiz, boolean keep, String reason, Integer score, boolean overflow) {
            this(quiz, keep, reason, score, overflow, false);
        }

        // 상한에 밀린 판정 — 점수·사유는 그대로, keep 만 내린다
        public FilterVerdict asOverflow() {
            return new FilterVerdict(quiz, false, reason, score, true, false);
        }

        // 근거 미매칭으로 채택 전에 제외된 판정 — 점수·사유는 그대로, keep 만 내린다
        public FilterVerdict asUnmatched() {
            return new FilterVerdict(quiz, false, reason, score, false, true);
        }
    }

    public ChunkOutcome {
        concepts = concepts == null ? List.of() : List.copyOf(concepts);
        generated = generated == null ? List.of() : List.copyOf(generated);
        verdicts = verdicts == null ? List.of() : List.copyOf(verdicts);
        calls = calls == null ? List.of() : List.copyOf(calls);
        vocab = vocab == null ? List.of() : List.copyOf(vocab);
    }

    public static ChunkOutcome running(int index) {
        return new ChunkOutcome(index, ChunkStatus.RUNNING, null, null, null, null, List.of(), List.of(), 0, List.of(),
                List.of(), 0L);
    }

    // 통과 문항 — COMPLETED 청크에서 verdict 가 keep 이거나 verdict 가 없는 문항(생성 순서 유지). 그 외 상태는 빈 목록
    public List<GeneratedQuiz> kept() {
        if (status != ChunkStatus.COMPLETED) {
            return List.of();
        }
        List<GeneratedQuiz> kept = new ArrayList<>();
        for (int i = 0; i < generated.size(); i++) {
            int quizNumber = i + 1;
            boolean keep = verdicts.stream().filter(v -> v.quiz() == quizNumber).findFirst()
                    .map(FilterVerdict::keep).orElse(true);
            if (keep) {
                kept.add(generated.get(i));
            }
        }
        return List.copyOf(kept);
    }

    // 근거 미매칭으로 채택 전에 제외된 문항 수 — COMPLETED 청크만(계측용). 그 외 상태는 0
    public int unmatched() {
        if (status != ChunkStatus.COMPLETED) {
            return 0;
        }
        return (int) verdicts.stream().filter(FilterVerdict::unmatched).count();
    }
}
