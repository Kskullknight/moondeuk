package kr.moondeuk.api.review.generation.domain.staged;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.domain.staged.StagedGeneration.Topic;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

class StagedGenerationTest {

    private static final Concept PROCESS = new Concept(1, "프로세스", "실행 중인 프로그램");
    private static final Concept THREAD = new Concept(2, "스레드", "실행 단위");

    private static GeneratedQuiz quiz(String question, Integer conceptIndex) {
        return new GeneratedQuiz(question, "가", List.of("가", "나", "다", "라"), conceptIndex, false, "근거",
                List.of(3), true);
    }

    private static Topic topic(int seq, String title, String learningGoal, List<GeneratedQuiz> quizzes) {
        return Topic.of(seq, title, learningGoal, "청크 " + seq, List.of(PROCESS, THREAD), quizzes);
    }

    @Nested
    class 펼치기 {

        @Test
        void 청크순_문항순으로_보기까지_옮긴다() {
            // given
            StagedGeneration generation = new StagedGeneration(List.of(
                    topic(1, "제목 1", "목표 1", List.of(quiz("1-1", 1), quiz("1-2", 1))),
                    topic(2, "제목 2", "목표 2", List.of(quiz("2-1", 2)))));

            // when
            List<QuizCommand> quizzes = generation.quizzes();

            // then
            assertThat(quizzes).extracting(QuizCommand::question).containsExactly("1-1", "1-2", "2-1");
            assertThat(quizzes.get(0).answer()).isEqualTo("가");
            assertThat(quizzes.get(0).choices()).containsExactly("가", "나", "다", "라");
            assertThat(quizzes.get(0).sourceFileId()).isNull();
        }

        @Test
        void 문항마다_나온_주제와_묻는_개념의_ID를_태깅한다() {
            // given
            Topic first = topic(1, "제목", "목표", List.of(quiz("q1", 1), quiz("q2", 2)));
            Topic second = topic(2, "제목", "목표", List.of(quiz("q3", 1)));

            // when
            List<QuizCommand> quizzes = new StagedGeneration(List.of(first, second)).quizzes();

            // then — conceptIndex(청크 안 1-base 번호)가 그 주제의 개념 ID 로 바뀐다
            assertThat(quizzes).extracting(QuizCommand::topicId)
                    .containsExactly(first.id(), first.id(), second.id());
            assertThat(quizzes).extracting(QuizCommand::conceptId).containsExactly(
                    first.concepts().get(0).id(), first.concepts().get(1).id(), second.concepts().get(0).id());
        }

        @Test
        void 개념_범위_밖이거나_번호_없는_문항은_개념_ID_없이_주제만_태깅한다() {
            // given
            Topic topic = topic(1, "제목", "목표", List.of(quiz("범위 밖", 9), quiz("번호 없음", null)));

            // when
            List<QuizCommand> quizzes = new StagedGeneration(List.of(topic)).quizzes();

            // then
            assertThat(quizzes).extracting(QuizCommand::topicId).containsOnly(topic.id());
            assertThat(quizzes).extracting(QuizCommand::conceptId).containsOnlyNulls();
        }

        @Test
        void 근거_문장과_쪽수를_싣는다() {
            // given — DEV-628: 모델이 옮긴 근거와 EvidenceLocator 가 낸 쪽수가 그대로 저장 커맨드로 간다
            GeneratedQuiz quiz = new GeneratedQuiz("q1", "가", List.of("가", "나", "다", "라"), 1, false,
                    "프로세스는 실행 중인 프로그램이다.", List.of(3, 4), true);
            Topic topic = topic(1, "제목", "목표", List.of(quiz));

            // when
            List<QuizCommand> quizzes = new StagedGeneration(List.of(topic)).quizzes();

            // then
            assertThat(quizzes.get(0).evidenceSentence()).isEqualTo("프로세스는 실행 중인 프로그램이다.");
            assertThat(quizzes.get(0).evidencePages()).containsExactly(3, 4);
        }

        @Test
        void 쪽_정보가_없는_자료는_쪽수가_빈_목록이다() {
            // given — md·txt 는 쪽 라벨이 없어 EvidenceLocator 가 찾아도 pages 는 빈 목록
            GeneratedQuiz quiz = new GeneratedQuiz("q1", "가", List.of("가", "나", "다", "라"), 1, false, "근거",
                    List.of(), true);

            // when
            List<QuizCommand> quizzes = new StagedGeneration(List.of(topic(1, "제목", "목표", List.of(quiz)))).quizzes();

            // then — null(리포트 메타 없음)과 빈 목록(단계 경로지만 쪽 없음)을 구분한다
            assertThat(quizzes.get(0).evidenceSentence()).isEqualTo("근거");
            assertThat(quizzes.get(0).evidencePages()).isEmpty();
        }

        @Test
        void 근거를_원문에서_못_찾은_문항은_저장하지_않는다() {
            // given — evidenceMatched=false 는 모델이 근거를 지어냈을 수 있다는 신호(사용자 결정 2026-10-20)
            GeneratedQuiz matched = new GeneratedQuiz("찾음", "가", List.of("가", "나", "다", "라"), 1, false, "근거",
                    List.of(3), true);
            GeneratedQuiz unmatched = new GeneratedQuiz("못 찾음", "가", List.of("가", "나", "다", "라"), 1, false,
                    "지어낸 근거", List.of(3, 4, 5), false);
            StagedGeneration generation = new StagedGeneration(List.of(
                    topic(1, "제목", "목표", List.of(matched, unmatched)),
                    topic(2, "제목", "목표", List.of(unmatched))));

            // when / then
            assertThat(generation.quizzes()).extracting(QuizCommand::question).containsExactly("찾음");
            assertThat(generation.unmatched()).isEqualTo(2);
        }
    }

    @Nested
    class 주제 {

        @Test
        void 주제와_개념은_서로_다른_ID를_미리_받는다() {
            // when
            Topic topic = topic(1, "제목", "목표", List.of());

            // then — 퀴즈가 폴더와 함께 만들어지기 전에 ID 가 정해져 있어야 한다
            assertThat(topic.id()).isNotBlank();
            assertThat(topic.concepts()).extracting(StagedGeneration.TopicConcept::id)
                    .doesNotContainNull().doesNotHaveDuplicates().doesNotContain(topic.id());
            assertThat(topic.concepts()).extracting(StagedGeneration.TopicConcept::index).containsExactly(1, 2);
        }

        @Test
        void 제목이_비면_학습_목표를_쓴다() {
            assertThat(topic(1, " ", "프로세스 이해", List.of()).title()).isEqualTo("프로세스 이해");
        }

        @Test
        void 제목도_학습_목표도_없으면_주제_번호() {
            assertThat(topic(3, "", "", List.of()).title()).isEqualTo("주제 3");
        }

        @Test
        void 학습_목표로_대신할_때도_100자로_자른다() {
            assertThat(topic(1, "", "가".repeat(300), List.of()).title()).hasSize(100);
        }

        @Test
        void 개념명은_concept_컬럼_길이_255자로_자른다() {
            // when
            Topic topic = Topic.of(1, "제목", "목표", "청크", List.of(new Concept(1, "가".repeat(300), "정의")),
                    List.of());

            // then
            assertThat(topic.concepts().get(0).name()).hasSize(255);
            assertThat(topic.concepts().get(0).definition()).isEqualTo("정의");
        }
    }

    @Nested
    class 원문 {

        @Test
        void 전사본_청크는_쪽이_바뀔_때마다_쪽_구분자를_다시_넣는다() {
            // given — 문장 라벨 p3·p3·p4 (청킹이 구분자를 떼어 라벨로 남긴다)
            List<Fragment> sentences = List.of(new Fragment(0, 0, "p3", "A."), new Fragment(1, 0, "p3", "B."),
                    new Fragment(2, 0, "p4", "C."));

            // when
            String text = StagedGeneration.sourceTextOf(sentences, "A.\nB.\nC.");

            // then — topic.source_text 는 <<<PAGE n>>> 포함(DEV-626 스키마), 근거 쪽수 계산(DEV-628)이 다시 읽는다
            assertThat(text).isEqualTo("<<<PAGE 3>>>\nA.\nB.\n<<<PAGE 4>>>\nC.");
        }

        @Test
        void 쪽_정보가_없는_청크는_청크_원문_그대로() {
            // given — md·txt 는 라벨이 없다
            List<Fragment> sentences = List.of(new Fragment(0, 0, null, "A."), new Fragment(1, 0, null, "B."));

            // when / then
            assertThat(StagedGeneration.sourceTextOf(sentences, "A.\nB.")).isEqualTo("A.\nB.");
        }
    }
}
