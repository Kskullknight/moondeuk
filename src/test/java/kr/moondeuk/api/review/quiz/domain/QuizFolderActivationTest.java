package kr.moondeuk.api.review.quiz.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class QuizFolderActivationTest {

    private QuizFolder folder() {
        return QuizFolder.create("member-1", SourceType.FILE, "file-1", "노트",
                List.of(new QuizCommand("q1", "a1"), new QuizCommand("q2", "a2"))).folder();
    }

    @Test
    void 비활성화하면_하위_퀴즈_전체에_전파된다() {
        // given
        QuizFolder folder = folder();

        // when
        folder.deactivate();

        // then
        assertThat(folder.isActive()).isFalse();
        assertThat(folder.getQuizzes()).allSatisfy(quiz -> assertThat(quiz.isActive()).isFalse());
    }

    @Test
    void 활성화하면_하위_퀴즈_전체에_전파된다() {
        // given
        QuizFolder folder = folder();
        folder.deactivate();

        // when
        folder.activate();

        // then
        assertThat(folder.isActive()).isTrue();
        assertThat(folder.getQuizzes()).allSatisfy(quiz -> assertThat(quiz.isActive()).isTrue());
    }

    @Test
    void 활성_상태_변경은_수정시각을_갱신한다() {
        // given
        QuizFolder folder = folder();
        var before = folder.getUpdatedAt();

        // when
        folder.deactivate();

        // then
        assertThat(folder.getUpdatedAt()).isAfterOrEqualTo(before);
    }
}
