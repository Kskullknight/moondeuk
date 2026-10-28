package kr.moondeuk.api.review.report;

import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.LearningRecord;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.TopicPlan;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationTopicGenerator;
import kr.moondeuk.api.review.generation.application.regenerate.WeakConceptAnalyzer;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DEV-634 약점 분석 — 리포트 창의 퀴즈별 마지막 풀이로 약점·정상 개념을 가르고 슬롯을 배분해 주제별 계획을 만든다.
 * 시드는 {@link WeakRegenerationApiTestSupport} 와 같다(q2/개념A2 만 AGAIN).
 */
class WeakConceptAnalyzerTest extends WeakRegenerationApiTestSupport {

    @Autowired
    WeakConceptAnalyzer analyzer;

    @Test
    void 약점은_창_안_마지막_풀이가_AGAIN인_개념이고_나머지_폴더_개념은_정상이다() throws Exception {
        Seed seed = seedRegenerableCycleWithExtraQuiz("sub-analyzer-partition"); // N=5, W=1

        RegenerationPlan plan = analyze(seed);

        assertThat(plan.targetCount()).isEqualTo(5);
        assertThat(plan.weakCount()).isEqualTo(1);
        assertThat(plan.weakSlots()).isEqualTo(2);
        assertThat(plan.normalSlots()).isEqualTo(3);
        assertThat(names(plan.topics().stream().flatMap(t -> t.weak().stream()).toList())).containsExactly("개념A2");
        assertThat(names(plan.topics().stream().flatMap(t -> t.normal().stream()).toList()))
                .containsExactly("개념A1", "개념B1", "개념B2");
        TopicPlan topicA = topic(plan, "주제A");
        assertThat(topicA.previousActiveCount()).isEqualTo(3);
        assertThat(topicA.slots().values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(3);
        Concept a1 = topicA.normal().get(0);
        assertThat(topicA.previousQuestionsByConcept().get(a1.getId())).containsExactlyInAnyOrder("질문1", "질문5");
    }

    @Test
    void 정상_개념은_전부_1개씩_받아_계획에서_빠지지_않는다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-analyzer-prune"); // N=4, W=1 → 약점 2 + 정상 3 = 5(상한 없음)

        RegenerationPlan plan = analyze(seed);

        assertThat(plan.weakSlots()).isEqualTo(2);
        assertThat(plan.normalSlots()).isEqualTo(3);
        List<Concept> normal = plan.topics().stream().flatMap(t -> t.normal().stream()).toList();
        assertThat(normal).hasSize(3);
        assertThat(names(normal)).containsExactlyInAnyOrder("개념A1", "개념B1", "개념B2");
        for (TopicPlan topic : plan.topics()) {
            assertThat(topic.slots().values()).allSatisfy(slot -> assertThat(slot).isPositive());
        }
    }

    @Test
    void 학습_기록은_개념당_마지막_오답_1건이다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-analyzer-record");
        saveLog(seed.quizzes().get(1).getId(), Grade.AGAIN, Instant.parse("2026-10-09T01:00:00Z"), "오답2-2");

        RegenerationPlan plan = analyze(seed);

        List<LearningRecord> records = plan.topics().stream().flatMap(t -> t.records().stream()).toList();
        assertThat(records).hasSize(1);
        LearningRecord record = records.get(0);
        assertThat(record.conceptName()).isEqualTo("개념A2");
        assertThat(record.previousQuestion()).isEqualTo("질문2");
        assertThat(record.correctAnswer()).isEqualTo("정답2");
        assertThat(record.selectedChoice()).isEqualTo("오답2-2");
    }

    // 혼합 폴더(VOCAB + LLM) — VOCAB 은 자리 수 기반이라 배분기에서 빠지고, LLM 배분은 N − VOCAB 자리 안에서만 한다(총량 ≤ N)
    @Test
    void VOCAB과_LLM이_섞인_폴더는_VOCAB_자리를_빼고_LLM에만_배분한다() throws Exception {
        String memberId = subjectOf(login("sub-analyzer-mixed"));
        List<QuizCommand> commands = new java.util.ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            commands.add(quizCommand(i));
        }
        QuizFolder created = QuizFolder.create(memberId, "혼합폴더",
                List.of(new QuizFolderSource("file-1", SourceType.FILE)), commands).folder();
        quizFolderRepository.save(created);
        List<Quiz> quizzes = created.getQuizzes();
        Topic vocab = Topic.create(created.getId(), "file-1", 0, "단어장", "apple - 사과", KnowledgeType.VOCAB,
                Instant.now());
        Topic fact = Topic.create(created.getId(), "file-1", 1, "사실", SOURCE_TEXT, KnowledgeType.FACT, Instant.now());
        topicRepository.saveAll(List.of(vocab, fact));
        List<Concept> concepts = new java.util.ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Topic topic = i < 4 ? vocab : fact;
            concepts.add(concept(topic, quizzes.get(i), (i < 4 ? "단어" : "개념L") + (i + 1), "정의" + (i + 1)));
            jdbcTemplate.update("UPDATE quiz SET topic_id = ? WHERE quiz_id = ?", topic.getId(), quizzes.get(i).getId());
        }
        conceptRepository.saveAll(concepts);
        for (int i = 0; i < 8; i++) {
            boolean wrong = i == 0 || i == 5; // 단어1(VOCAB)·개념L6(LLM) 오답
            saveLog(quizzes.get(i).getId(), wrong ? Grade.AGAIN : Grade.GOOD,
                    Instant.parse("2026-10-06T01:00:00Z").plusSeconds(i), wrong ? "오답" : null);
        }
        FolderReport report = FolderReport.start(created.getId(), 1, PERIOD_START).complete(COMPLETED_AT);
        folderReportRepository.save(report);

        RegenerationPlan plan = analyze(new Seed(null, created.getId(), report.getId(), quizzes));

        assertThat(plan.targetCount()).isEqualTo(8);
        assertThat(plan.vocabSeats()).isEqualTo(4);
        assertThat(plan.weakCount()).as("VOCAB 약점 단어도 W 에 센다").isEqualTo(2);
        // LLM 개념 4개(L5~L8) 중 L6 약점 → 2 + 정상 3 = 5. VOCAB 자리(4)는 배분기 밖
        assertThat(plan.weakSlots()).isEqualTo(2);
        assertThat(plan.normalSlots()).isEqualTo(3);
        Set<String> vocabIds = new TreeSet<>(concepts.subList(0, 4).stream().map(Concept::getId).toList());
        for (TopicPlan topic : plan.topics()) {
            assertThat(topic.slots().keySet()).doesNotContainAnyElementsOf(vocabIds);
        }
        TopicPlan vocabPlan = topic(plan, "단어장");
        assertThat(vocabPlan.previousActiveCount()).isEqualTo(4);
        assertThat(names(vocabPlan.weak())).containsExactly("단어1");
        assertThat(vocabPlan.records()).hasSize(1);
        TopicPlan factPlan = topic(plan, "사실");
        assertThat(names(factPlan.weak())).containsExactly("개념L6");
        assertThat(factPlan.slots().values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(5);
    }

    // Review Focus 3 — 문장으로 못 자르는 원문(빈 문자열·null)은 근거 위치만 못 찾을 뿐 생성은 계속한다
    @Test
    void 문장이_없는_source_text도_빈_목록으로_진행한다() {
        assertThat(RegenerationTopicGenerator.sentencesOf("")).isEmpty();
        assertThat(RegenerationTopicGenerator.sentencesOf("   ")).isEmpty();
        assertThat(RegenerationTopicGenerator.sentencesOf(null)).isEmpty();
        assertThat(RegenerationTopicGenerator.sentencesOf(SOURCE_TEXT)).isNotEmpty();
    }

    private RegenerationPlan analyze(Seed seed) {
        // findById 가 lazy 컬렉션을 매핑하므로 트랜잭션 안에서 읽는다(러너와 같은 방식)
        QuizFolder folder = new TransactionTemplate(transactionManager)
                .execute(status -> quizFolderRepository.findById(seed.folderId()).orElseThrow());
        FolderReport report = folderReportRepository.findById(seed.reportId()).orElseThrow();
        List<FolderReport> history = folderReportRepository.findAllByFolderId(seed.folderId());
        return analyzer.analyze(folder, report, history);
    }

    private static TopicPlan topic(RegenerationPlan plan, String title) {
        return plan.topics().stream().filter(t -> title.equals(t.topic().getTitle())).findFirst().orElseThrow();
    }

    private static Set<String> names(List<Concept> concepts) {
        return new TreeSet<>(concepts.stream().map(Concept::getName).toList());
    }
}
