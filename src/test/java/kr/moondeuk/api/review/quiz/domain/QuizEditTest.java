package kr.moondeuk.api.review.quiz.domain;

import kr.moondeuk.api.review.quiz.exception.EmptyQuizAnswerException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizQuestionException;
import kr.moondeuk.api.review.quiz.exception.QuizNotFoundException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuizEditTest {

    private QuizFolder folder() {
        return QuizFolder.create("owner-1", SourceType.NOTION, "source-1", "노트",
                List.of(new QuizCommand("DDD란?", "도메인 주도 설계", java.util.List.of("도메인 주도 설계", "도메인 주도 설계-b2", "도메인 주도 설계-b3", "도메인 주도 설계-b4")))).folder();
    }

    @Nested
    class 퀴즈_질문_수정 {

        @Test
        void 유효한_질문으로_수정하면_질문과_수정시각이_갱신된다() {
            // given
            QuizFolder folder = folder();
            Quiz quiz = folder.getQuizzes().get(0);
            Instant before = quiz.getUpdatedAt();

            // when
            folder.editQuizQuestion(quiz.getId(), "OOP란?");

            // then
            assertThat(quiz.getQuestion()).isEqualTo("OOP란?");
            assertThat(quiz.getUpdatedAt()).isAfterOrEqualTo(before);
        }

        @Test
        void 빈_질문으로_수정하면_EmptyQuizQuestionException을_던진다() {
            // given
            QuizFolder folder = folder();
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            assertThatThrownBy(() -> folder.editQuizQuestion(quizId, "   "))
                    .isInstanceOf(EmptyQuizQuestionException.class);
        }

        @Test
        void 존재하지_않는_퀴즈를_수정하면_QuizNotFoundException을_던진다() {
            // given
            QuizFolder folder = folder();

            // when & then
            assertThatThrownBy(() -> folder.editQuizQuestion("no-such-id", "질문"))
                    .isInstanceOf(QuizNotFoundException.class);
        }
    }

    @Nested
    class 퀴즈_정답_수정 {

        @Test
        void 유효한_정답으로_수정하면_정답과_수정시각이_갱신된다() {
            // given
            QuizFolder folder = folder();
            Quiz quiz = folder.getQuizzes().get(0);
            String newAnswer = quiz.getChoices().get(1); // 기존 보기 중 하나로 정답 변경

            // when
            folder.editQuizAnswer(quiz.getId(), newAnswer);

            // then
            assertThat(quiz.getAnswer()).isEqualTo(newAnswer);
        }

        @Test
        void 기존_보기_텍스트로_수정하면_정답이_재지정되고_보기는_그대로다() {
            // given
            QuizFolder folder = folder();
            Quiz quiz = folder.getQuizzes().get(0);
            List<String> before = quiz.getChoices();

            // when
            folder.editQuizAnswer(quiz.getId(), before.get(2));

            // then
            assertThat(quiz.getAnswerNumber()).isEqualTo(2);
            assertThat(quiz.getChoices()).isEqualTo(before);
        }

        @Test
        void 보기에_없는_새_정답이면_정답_보기_내용이_교체된다() {
            // given
            QuizFolder folder = folder();
            Quiz quiz = folder.getQuizzes().get(0);
            int answerNumber = quiz.getAnswerNumber();

            // when — UI 의 정답 자유 편집 = 정답 보기 내용 수정 (DEV-340)
            folder.editQuizAnswer(quiz.getId(), "도메인 주도 개발론");

            // then — 정답 번호는 유지되고 그 보기의 텍스트만 바뀐다
            assertThat(quiz.getAnswerNumber()).isEqualTo(answerNumber);
            assertThat(quiz.getAnswer()).isEqualTo("도메인 주도 개발론");
            assertThat(quiz.getChoices().get(answerNumber)).isEqualTo("도메인 주도 개발론");
            assertThat(quiz.getChoices()).hasSize(4)
                    .containsOnlyOnce("도메인 주도 개발론")
                    .doesNotContain("도메인 주도 설계");
        }

        @Test
        void 빈_정답으로_수정하면_EmptyQuizAnswerException을_던진다() {
            // given
            QuizFolder folder = folder();
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            assertThatThrownBy(() -> folder.editQuizAnswer(quizId, ""))
                    .isInstanceOf(EmptyQuizAnswerException.class);
        }
    }

    @Nested
    class 퀴즈_추가 {

        @Test
        void draft로_퀴즈를_추가하면_폴더에_소속된_퀴즈가_생긴다() {
            // given
            QuizFolder folder = folder();

            // when
            Quiz added = folder.addQuiz(new QuizCommand("TDD란?", "테스트 주도 개발",
                    List.of("테스트 주도 개발", "도메인 주도 설계", "행위 주도 개발", "타입 주도 개발")));

            // then
            assertThat(folder.getQuizzes()).hasSize(2);
            assertThat(added.getFolderId()).isEqualTo(folder.getId());
            assertThat(added.isActive()).isTrue();
        }

        @Test
        void 빈_질문이나_정답이면_예외를_던지고_추가하지_않는다() {
            // given
            QuizFolder folder = folder();

            // when & then
            assertThatThrownBy(() -> folder.addQuiz(new QuizCommand("  ", "정답", java.util.List.of("정답", "정답-b2", "정답-b3", "정답-b4"))))
                    .isInstanceOf(EmptyQuizQuestionException.class);
            assertThatThrownBy(() -> folder.addQuiz(new QuizCommand("질문", null)))
                    .isInstanceOf(EmptyQuizAnswerException.class);
            assertThat(folder.getQuizzes()).hasSize(1);
        }

        @Test
        void 비활성_폴더에_추가하면_새_퀴즈도_비활성으로_시작한다() {
            // given
            QuizFolder folder = folder();
            folder.deactivate();

            // when
            Quiz added = folder.addQuiz(new QuizCommand("TDD란?", "테스트 주도 개발",
                    List.of("테스트 주도 개발", "도메인 주도 설계", "행위 주도 개발", "타입 주도 개발")));

            // then
            assertThat(added.isActive()).isFalse();
        }
    }

    @Nested
    class 퀴즈_삭제 {

        @Test
        void 퀴즈를_삭제하면_목록에서_제거된다() {
            // given
            QuizFolder folder = QuizFolder.create("owner-1", SourceType.NOTION, "source-1", "노트",
                    List.of(new QuizCommand("q1", "a1", java.util.List.of("a1", "a1-b2", "a1-b3", "a1-b4")), new QuizCommand("q2", "a2", java.util.List.of("a2", "a2-b2", "a2-b3", "a2-b4")))).folder();
            String targetId = folder.getQuizzes().get(0).getId();

            // when
            folder.removeQuiz(targetId);

            // then
            assertThat(folder.getQuiz(targetId)).isEmpty();
            assertThat(folder.getQuizzes()).hasSize(1);
        }

        @Test
        void 존재하지_않는_퀴즈를_삭제하면_QuizNotFoundException을_던진다() {
            // given
            QuizFolder folder = folder();

            // when & then
            assertThatThrownBy(() -> folder.removeQuiz("no-such-id"))
                    .isInstanceOf(QuizNotFoundException.class);
        }

        @Test
        void 마지막_퀴즈를_삭제해도_정상_삭제된다() {
            // given
            QuizFolder folder = folder();
            String targetId = folder.getQuizzes().get(0).getId();

            // when
            folder.removeQuiz(targetId);

            // then
            assertThat(folder.getQuizzes()).isEmpty();
        }
    }
}
