package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.LearningRecord;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.TopicPlan;
import kr.moondeuk.api.review.generation.application.regenerate.WeakRegenerationAllocator.Allocation;
import kr.moondeuk.api.review.generation.application.regenerate.WeakRegenerationAllocator.NormalConcept;
import kr.moondeuk.api.review.generation.application.regenerate.WeakRegenerationAllocator.WeakConcept;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.repository.FolderReportQueryReader;
import kr.moondeuk.api.review.report.repository.FolderReportQueryReader.ConceptGradeCount;
import kr.moondeuk.api.review.report.repository.FolderReportQueryReader.SolvedQuizRow;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DEV-634 약점 분석 — 리포트 창의 풀이로 약점·정상 개념을 가르고 슬롯을 배분해 주제별 생성 계획을 만든다.
 *
 * <ul>
 *   <li>약점 = 창 안 퀴즈별 마지막 풀이가 AGAIN 인 개념(개념 없는 퀴즈 제외). 정상 = 폴더의 그 외 개념 전부(두 목록은 겹치지 않는다).</li>
 *   <li>N = 폴더의 활성·개념 있는 퀴즈 수. 타이브레이크는 개념별 누적 AGAIN·GOOD 수(전체 기간, 삭제 퀴즈 포함).</li>
 *   <li>학습 기록 = 약점 개념마다 창 안 마지막 AGAIN 풀이 1건(질문·당시 정답·고른 보기).</li>
 *   <li>배정 0 인 개념은 계획에서 빠진다 — 프롬프트에 올라가지 않는다(§4.2 탈락).</li>
 *   <li>VOCAB 주제는 자리 수(활성·개념 있는 퀴즈 수) 기반이라 배분기에서 빠진다 — LLM 개념은 N − VOCAB 자리 합을 나눠 받는다.
 *       VOCAB 약점 단어도 W 에는 센다.</li>
 * </ul>
 * 폴더(QuizFolder)는 호출 측이 트랜잭션 안에서 읽어 넘긴다(lazy 컬렉션).
 */
@Component
public class WeakConceptAnalyzer {

    private static final String AGAIN = "AGAIN";
    private static final String GOOD = "GOOD";

    private final FolderReportQueryReader reader;
    private final TopicRepository topicRepository;
    private final ConceptRepository conceptRepository;

    public WeakConceptAnalyzer(FolderReportQueryReader reader, TopicRepository topicRepository,
                               ConceptRepository conceptRepository) {
        this.reader = reader;
        this.topicRepository = topicRepository;
        this.conceptRepository = conceptRepository;
    }

    public RegenerationPlan analyze(QuizFolder folder, FolderReport report, List<FolderReport> history) {
        String folderId = folder.getId();
        List<SolvedQuizRow> rows = reader.solvedInWindow(folderId, report.windowFrom(history),
                report.getCompletedAt());
        Set<String> weakIds = new LinkedHashSet<>();
        for (SolvedQuizRow last : FolderReportQueryReader.lastByQuiz(rows).values()) {
            if (last.conceptId() != null && AGAIN.equals(last.grade())) {
                weakIds.add(last.conceptId());
            }
        }

        List<Topic> topics = topicRepository.findAllByFolderId(folderId);
        List<Concept> concepts = topics.isEmpty() ? List.of()
                : conceptRepository.findAllByTopicIdIn(topics.stream().map(Topic::getId).toList());
        // 폴더 개념 행이 없는 약점(이론상 없음)은 생성할 주제를 몰라 배분에서 뺀다
        Set<String> known = new LinkedHashSet<>(concepts.stream().map(Concept::getId).toList());
        weakIds.retainAll(known);

        Map<String, long[]> counts = new HashMap<>(); // conceptId → [AGAIN, GOOD]
        for (ConceptGradeCount count : reader.conceptGradeCounts(folderId)) {
            long[] pair = counts.computeIfAbsent(count.conceptId(), k -> new long[2]);
            if (AGAIN.equals(count.grade())) {
                pair[0] += count.count();
            } else if (GOOD.equals(count.grade())) {
                pair[1] += count.count();
            }
        }
        Map<String, List<String>> previousQuestions = new HashMap<>();
        Map<String, Integer> activeByTopic = new HashMap<>();
        for (Quiz quiz : folder.getQuizzes()) {
            if (quiz.getConceptId() == null) {
                continue; // 개념 없는 구 퀴즈는 교체 대상도 N 도 아니다
            }
            previousQuestions.computeIfAbsent(quiz.getConceptId(), k -> new ArrayList<>()).add(quiz.getQuestion());
            if (quiz.getTopicId() != null) {
                activeByTopic.merge(quiz.getTopicId(), 1, Integer::sum);
            }
        }

        // VOCAB 주제는 자리 수 기반 — 배분기에서 빠지고 N 에서 그 자리만큼 뺀 나머지를 LLM 개념에 배분한다(혼합 폴더 총량 ≤ N)
        Set<String> vocabTopicIds = new LinkedHashSet<>();
        int vocabSeats = 0;
        for (Topic topic : topics) {
            if (topic.getKnowledgeType() == KnowledgeType.VOCAB) {
                vocabTopicIds.add(topic.getId());
                vocabSeats += activeByTopic.getOrDefault(topic.getId(), 0);
            }
        }
        List<WeakConcept> weak = new ArrayList<>();
        List<NormalConcept> normal = new ArrayList<>();
        for (Concept concept : concepts) {
            if (vocabTopicIds.contains(concept.getTopicId())) {
                continue;
            }
            long[] pair = counts.getOrDefault(concept.getId(), new long[2]);
            if (weakIds.contains(concept.getId())) {
                weak.add(new WeakConcept(concept.getId(), (int) pair[0]));
            } else {
                normal.add(new NormalConcept(concept.getId(), (int) pair[1]));
            }
        }
        int targetCount = reader.countCurrentConceptQuizzes(folderId);
        int llmTarget = Math.max(0, targetCount - vocabSeats);
        Allocation allocation = WeakRegenerationAllocator.allocate(llmTarget, weak, normal, report.getId());
        Map<String, Integer> slots = allocation.slotsByConceptId();

        Map<String, LearningRecord> records = learningRecords(rows, weakIds, concepts);
        List<TopicPlan> plans = new ArrayList<>();
        int weakSlots = 0;
        int normalSlots = 0;
        for (Topic topic : topics) {
            List<Concept> topicConcepts = concepts.stream().filter(c -> c.getTopicId().equals(topic.getId())).toList();
            boolean vocab = vocabTopicIds.contains(topic.getId());
            List<Concept> topicWeak = new ArrayList<>();
            List<Concept> topicNormal = new ArrayList<>();
            List<LearningRecord> topicRecords = new ArrayList<>();
            Map<String, Integer> topicSlots = new LinkedHashMap<>();
            Map<String, List<String>> topicQuestions = new HashMap<>();
            for (Concept concept : topicConcepts) {
                if (previousQuestions.containsKey(concept.getId())) {
                    topicQuestions.put(concept.getId(), List.copyOf(previousQuestions.get(concept.getId())));
                }
                boolean isWeak = weakIds.contains(concept.getId());
                if (vocab) {
                    // VOCAB: 약점 단어는 반대 방향 1문항, 그 외 단어는 남은 자리의 2순위 후보 — 슬롯은 없다
                    (isWeak ? topicWeak : topicNormal).add(concept);
                    if (isWeak && records.containsKey(concept.getId())) {
                        topicRecords.add(records.get(concept.getId()));
                    }
                    continue;
                }
                int slot = slots.getOrDefault(concept.getId(), 0);
                if (slot <= 0) {
                    continue;
                }
                topicSlots.put(concept.getId(), slot);
                if (isWeak) {
                    topicWeak.add(concept);
                    weakSlots += slot;
                    if (records.containsKey(concept.getId())) {
                        topicRecords.add(records.get(concept.getId()));
                    }
                } else {
                    topicNormal.add(concept);
                    normalSlots += slot;
                }
            }
            int previousActiveCount = activeByTopic.getOrDefault(topic.getId(), 0);
            boolean skip = vocab ? previousActiveCount == 0 : topicWeak.isEmpty() && topicNormal.isEmpty();
            if (skip) {
                continue;
            }
            plans.add(new TopicPlan(topic, topicConcepts, topicWeak, topicNormal, topicRecords, topicSlots,
                    topicQuestions, previousActiveCount));
        }
        return new RegenerationPlan(targetCount, weakIds.size(), weakSlots, normalSlots, vocabSeats, plans);
    }

    // 약점 개념마다 창 안 마지막 AGAIN 풀이 — rows 는 시간 오름차순이라 뒤에 온 행이 덮는다
    private Map<String, LearningRecord> learningRecords(List<SolvedQuizRow> rows, Set<String> weakIds,
                                                        List<Concept> concepts) {
        Map<String, SolvedQuizRow> lastWrong = new LinkedHashMap<>();
        for (SolvedQuizRow row : rows) {
            if (row.conceptId() != null && weakIds.contains(row.conceptId()) && AGAIN.equals(row.grade())) {
                lastWrong.put(row.conceptId(), row);
            }
        }
        Map<String, List<String>> choices = reader.choicesOf(
                lastWrong.values().stream().map(SolvedQuizRow::quizId).distinct().toList());
        Map<String, String> names = new HashMap<>();
        concepts.forEach(concept -> names.put(concept.getId(), concept.getName()));
        Map<String, LearningRecord> records = new LinkedHashMap<>();
        lastWrong.forEach((conceptId, row) -> {
            List<String> quizChoices = choices.getOrDefault(row.quizId(), List.of());
            String answer = row.answerNumber() >= 0 && row.answerNumber() < quizChoices.size()
                    ? quizChoices.get(row.answerNumber()) : null;
            records.put(conceptId, new LearningRecord(conceptId, names.get(conceptId), row.question(), answer,
                    row.selectedChoice()));
        });
        return records;
    }
}
