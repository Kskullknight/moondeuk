package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.LearningRecord;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.TopicPlan;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.TopicResult;
import kr.moondeuk.api.review.generation.application.staged.StagedChunkRunner;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.EvidenceLocator;
import kr.moondeuk.api.review.generation.domain.staged.VocabEntry;
import kr.moondeuk.api.review.generation.domain.staged.VocabParser;
import kr.moondeuk.api.review.generation.domain.staged.VocabQuizAssembler;
import kr.moondeuk.api.review.generation.domain.staged.VocabQuizAssembler.Built;
import kr.moondeuk.api.review.generation.domain.staged.VocabQuizAssembler.Direction;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.topic.domain.Concept;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * DEV-634 VOCAB 트랙 재생성 — LLM 없이 템플릿 문항(VocabQuizAssembler)으로 주제의 자리 수(previousActiveCount)만큼 다시 채운다.
 *
 * <ul>
 *   <li>항목은 원문 파싱(VocabParser.parse). 파싱 항목이 {@link StagedChunkRunner#VOCAB_MIN_PARSED} 개 미만이면 형식을 못 읽은 것으로 보고
 *       주제의 개념 행(이미 출제된 단어)으로만 항목을 만든다(fromConcepts) — 이때 새 단어는 없다.</li>
 *   <li>약점 단어는 1문항 — 이전 문항(학습 기록)과 반대 방향.</li>
 *   <li>남은 자리는 아직 출제되지 않은 단어(주제 개념 이름에 없는 단어, 문서 순 균등 간격)부터, 모자라면 정상 개념 단어로 채운다.
 *       방향은 순번으로 번갈아. 새 단어는 개념 행을 새로 만들고(newConcepts), 기존 단어는 기존 개념에 붙인다.</li>
 *   <li>보기가 2개 미만인 문항은 버린다(VocabQuizAssembler 와 같다). 같은 seed·입력이면 같은 결과.</li>
 * </ul>
 */
public final class VocabRegenerationBuilder {

    private VocabRegenerationBuilder() {
    }

    public static TopicResult build(TopicPlan plan, List<Fragment> sentences, String seed) {
        String topicId = plan.topic().getId();
        List<VocabEntry> entries = entries(plan, sentences);
        if (entries.isEmpty()) {
            return TopicResult.empty();
        }
        Map<String, VocabEntry> byTerm = new LinkedHashMap<>();
        entries.forEach(entry -> byTerm.putIfAbsent(key(entry.term()), entry));
        List<VocabEntry> pool = List.copyOf(byTerm.values());
        Random random = new Random(seed == null ? 0 : seed.hashCode());

        List<QuizCommand> quizzes = new ArrayList<>();
        List<Concept> newConcepts = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (Concept concept : plan.weak()) {
            VocabEntry entry = byTerm.get(key(concept.getName()));
            if (entry == null) {
                continue;
            }
            Direction previous = VocabQuizAssembler.directionOf(previousQuestionOf(plan, concept), entry.term());
            Direction next = previous == Direction.WORD_TO_MEANING ? Direction.MEANING_TO_WORD
                    : Direction.WORD_TO_MEANING;
            Built built = VocabQuizAssembler.build(entry, pool, next, random);
            if (!usable(built)) {
                continue;
            }
            quizzes.add(command(built, topicId, concept.getId()));
            used.add(key(entry.term()));
        }

        int remaining = plan.previousActiveCount() - quizzes.size();
        if (remaining <= 0) {
            return new TopicResult(quizzes, newConcepts);
        }
        Map<String, Concept> existing = new LinkedHashMap<>();
        plan.topicConcepts().forEach(concept -> existing.putIfAbsent(key(concept.getName()), concept));
        Set<String> excluded = new HashSet<>(existing.keySet());
        excluded.addAll(used);
        // 1순위: 아직 출제되지 않은 단어 — 문서 순 균등 간격(앞쪽 알파벳 쏠림 방지)
        List<VocabEntry> candidates = new ArrayList<>(VocabQuizAssembler.select(entries, excluded, remaining));
        // 2순위: 정상 개념 단어(배정된 것만)
        for (Concept concept : plan.normal()) {
            if (candidates.size() >= remaining) {
                break;
            }
            VocabEntry entry = byTerm.get(key(concept.getName()));
            if (entry != null && !used.contains(key(entry.term()))) {
                candidates.add(entry);
                used.add(key(entry.term()));
            }
        }
        Instant now = Instant.now();
        for (int i = 0; i < candidates.size() && i < remaining; i++) {
            VocabEntry entry = candidates.get(i);
            Direction direction = i % 2 == 0 ? Direction.MEANING_TO_WORD : Direction.WORD_TO_MEANING;
            Built built = VocabQuizAssembler.build(entry, pool, direction, random);
            if (!usable(built)) {
                continue;
            }
            Concept concept = existing.get(key(entry.term()));
            if (concept == null) {
                concept = Concept.create(topicId, entry.term(), entry.meaning(), now);
                newConcepts.add(concept);
            }
            quizzes.add(command(built, topicId, concept.getId()));
        }
        return new TopicResult(quizzes, newConcepts);
    }

    // 파싱 항목(근거 행의 쪽수를 문장에서 찾는다) — 모자라면 주제 개념 행에서(근거는 단어가 든 첫 문장)
    private static List<VocabEntry> entries(TopicPlan plan, List<Fragment> sentences) {
        List<VocabEntry> parsed = VocabParser.parse(plan.topic().getSourceText()).stream()
                .map(entry -> entry.located(EvidenceLocator.locate(entry.evidence(), sentences)))
                .toList();
        if (parsed.size() >= StagedChunkRunner.VOCAB_MIN_PARSED) {
            return parsed;
        }
        List<ChunkOutcome.Concept> concepts = new ArrayList<>();
        for (int i = 0; i < plan.topicConcepts().size(); i++) {
            Concept concept = plan.topicConcepts().get(i);
            concepts.add(new ChunkOutcome.Concept(i + 1, concept.getName(), concept.getDefinition()));
        }
        return VocabParser.fromConcepts(concepts, sentences);
    }

    // 이전 방향의 기준 — 학습 기록(마지막 오답)의 질문, 없으면 지금 그 개념의 첫 활성 문항
    private static String previousQuestionOf(TopicPlan plan, Concept concept) {
        for (LearningRecord record : plan.records()) {
            if (concept.getId().equals(record.conceptId())) {
                return record.previousQuestion();
            }
        }
        List<String> questions = plan.previousQuestionsByConcept().getOrDefault(concept.getId(), List.of());
        return questions.isEmpty() ? null : questions.get(0);
    }

    // 보기 2개 미만(VocabQuizAssembler 와 같은 기준)이거나 저장 검증(중복 보기 등)을 못 넘는 문항은 버린다
    private static boolean usable(Built built) {
        return built.choices().size() >= 2
                && new QuizCommand(built.question(), built.answer(), built.choices()).hasValidChoices();
    }

    private static QuizCommand command(Built built, String topicId, String conceptId) {
        return new QuizCommand(built.question(), built.answer(), built.choices())
                .withReportMeta(topicId, conceptId, built.entry().evidence(), built.entry().pages());
    }

    private static String key(String term) {
        return term == null ? "" : term.strip().toLowerCase(Locale.ROOT);
    }
}
