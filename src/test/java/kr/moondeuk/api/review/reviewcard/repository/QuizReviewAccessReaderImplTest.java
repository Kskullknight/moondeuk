package kr.moondeuk.api.review.reviewcard.repository;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepositoryImpl;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.springframework.context.annotation.Import;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import({QuizReviewAccessReaderImpl.class, QuizFolderRepositoryImpl.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class QuizReviewAccessReaderImplTest extends AbstractIntegrationTest {

    @Autowired
    QuizReviewAccessReader reader;

    @Autowired
    QuizFolderRepository folderRepository;

    @Test
    void 존재하는_퀴즈의_소유자와_활성상태를_조회한다() {
        // given — 활성 폴더에 활성 퀴즈 하나 저장
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1", "폴더",
                List.of(new QuizCommand("q", "a"))).folder();
        folderRepository.save(folder);
        String quizId = folder.getQuizzes().get(0).getId();

        // when
        QuizReviewAccess access = reader.findByQuizId(quizId).orElseThrow();

        // then
        assertThat(access.memberId()).isEqualTo("member-1");
        assertThat(access.quizActive()).isTrue();
        assertThat(access.folderActive()).isTrue();
        assertThat(access.folderDeleted()).isFalse();
        assertThat(access.available()).isTrue();
        assertThat(access.ownedBy("member-1")).isTrue();
    }

    @Test
    void 없는_퀴즈면_empty를_반환한다() {
        // when & then
        assertThat(reader.findByQuizId("ghost")).isEmpty();
    }
}
