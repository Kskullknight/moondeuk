package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.LearningRecord;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.TopicPlan;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.TopicResult;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DEV-634 VOCAB 트랙 재생성 — LLM 없이 약점 단어는 이전과 반대 방향 1문항, 남은 자리는 아직 출제되지 않은 단어부터.
 */
class VocabRegenerationBuilderTest {

    private static final Instant NOW = Instant.parse("2026-10-26T00:00:00Z");
    private static final String PARSEABLE = String.join("\n",
            "apple - 사과", "banana - 바나나", "grape - 포도", "bus - 버스",
            "kiwi - 키위", "lemon - 레몬", "mango - 망고", "peach - 복숭아");

    @Test
    void 약점_단어는_이전과_반대_방향_1문항이다() {
        Fixture fx = new Fixture(PARSEABLE, 1);

        TopicResult result = VocabRegenerationBuilder.build(fx.plan(), fx.sentences(), "report-1");

        assertThat(result.quizzes()).hasSize(1);
        QuizCommand quiz = result.quizzes().get(0);
        assertThat(quiz.answer()).isEqualTo("apple");
        assertThat(quiz.choices()).contains("apple").hasSizeGreaterThanOrEqualTo(2);
        assertThat(quiz.conceptId()).isEqualTo(fx.apple.getId());
        assertThat(quiz.topicId()).isEqualTo(fx.topic.getId());
        assertThat(result.newConcepts()).isEmpty();
    }

    // Review Focus 4 — "apple 사과" 형식은 파서가 못 읽는다 → 개념 행으로만 항목을 만들고 새 단어는 없다
    @Test
    void 파서가_5개_미만이면_개념_행만_쓴다() {
        Fixture fx = new Fixture("apple 사과\nbanana 바나나\ngrape 포도\nbus 버스", 4);

        TopicResult result = VocabRegenerationBuilder.build(fx.plan(), fx.sentences(), "report-1");

        assertThat(result.newConcepts()).isEmpty();
        assertThat(result.quizzes()).isNotEmpty().hasSizeLessThanOrEqualTo(4);
        List<String> existing = fx.concepts.stream().map(Concept::getId).toList();
        assertThat(result.quizzes()).allSatisfy(quiz -> assertThat(existing).contains(quiz.conceptId()));
        assertThat(result.quizzes().stream().filter(q -> fx.apple.getId().equals(q.conceptId()))).hasSize(1);
    }

    @Test
    void 남은_자리는_미출제_단어_먼저_채운다() {
        Fixture fx = new Fixture(PARSEABLE, 4);

        TopicResult result = VocabRegenerationBuilder.build(fx.plan(), fx.sentences(), "report-1");

        // 약점 apple 1 + 남은 3자리는 미출제 4단어(kiwi·lemon·mango·peach) 중에서 — 정상 단어(banana)보다 먼저
        assertThat(result.quizzes()).hasSize(4);
        assertThat(result.newConcepts()).hasSize(3);
        assertThat(result.newConcepts()).allSatisfy(concept -> {
            assertThat(concept.getTopicId()).isEqualTo(fx.topic.getId());
            assertThat(concept.getName()).isIn("kiwi", "lemon", "mango", "peach");
        });
        List<String> newIds = result.newConcepts().stream().map(Concept::getId).toList();
        assertThat(result.quizzes().stream().filter(q -> newIds.contains(q.conceptId()))).hasSize(3);
        assertThat(result.quizzes().stream().map(QuizCommand::conceptId)).doesNotContain(fx.banana.getId());
    }

    @Test
    void 같은_seed면_같은_결과다() {
        Fixture fx = new Fixture(PARSEABLE, 4);

        TopicResult first = VocabRegenerationBuilder.build(fx.plan(), fx.sentences(), "report-1");
        TopicResult second = VocabRegenerationBuilder.build(fx.plan(), fx.sentences(), "report-1");

        assertThat(second.quizzes().stream().map(VocabRegenerationBuilderTest::shape).toList())
                .isEqualTo(first.quizzes().stream().map(VocabRegenerationBuilderTest::shape).toList());
        assertThat(second.newConcepts().stream().map(Concept::getName).toList())
                .isEqualTo(first.newConcepts().stream().map(Concept::getName).toList());
    }

    private static String shape(QuizCommand quiz) {
        return quiz.question() + "|" + quiz.answer() + "|" + quiz.choices();
    }

    /** VOCAB 주제 하나: 기존 개념 apple(약점)·banana(정상)·grape·bus, apple 의 옛 문항은 단어→뜻. */
    private static final class Fixture {
        final Topic topic;
        final Concept apple;
        final Concept banana;
        final List<Concept> concepts;
        final int previousActiveCount;

        Fixture(String sourceText, int previousActiveCount) {
            this.topic = Topic.create("folder-1", "file-1", 0, "단어장", sourceText, KnowledgeType.VOCAB, NOW);
            this.apple = Concept.create(topic.getId(), "apple", "사과", NOW);
            this.banana = Concept.create(topic.getId(), "banana", "바나나", NOW);
            this.concepts = List.of(apple, banana, Concept.create(topic.getId(), "grape", "포도", NOW),
                    Concept.create(topic.getId(), "bus", "버스", NOW));
            this.previousActiveCount = previousActiveCount;
        }

        TopicPlan plan() {
            Map<String, Integer> slots = new LinkedHashMap<>();
            slots.put(apple.getId(), 2);
            slots.put(banana.getId(), 1);
            return new TopicPlan(topic, concepts, List.of(apple), List.of(banana),
                    List.of(new LearningRecord(apple.getId(), "apple", "'apple'의 뜻은?", "사과", "바나나")),
                    slots, Map.of(apple.getId(), List.of("'apple'의 뜻은?")), previousActiveCount);
        }

        List<Fragment> sentences() {
            List<Fragment> fragments = new ArrayList<>();
            String[] lines = topic.getSourceText().split("\n");
            for (int i = 0; i < lines.length; i++) {
                fragments.add(new Fragment(i, 0, null, lines[i]));
            }
            return fragments;
        }
    }
}
