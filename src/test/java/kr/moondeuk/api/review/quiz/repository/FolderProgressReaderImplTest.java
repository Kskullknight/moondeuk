package kr.moondeuk.api.review.quiz.repository;

import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepository;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepositoryImpl;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.springframework.context.annotation.Import;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import({FolderProgressReaderImpl.class, QuizFolderRepositoryImpl.class, ReviewLogRepositoryImpl.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class FolderProgressReaderImplTest extends AbstractIntegrationTest {

    @Autowired
    FolderProgressReader reader;

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    ReviewLogRepository logRepository;

    @Autowired
    TestEntityManager em;

    @Test
    void 마지막_채점이_EASY인_퀴즈만_폴더별로_센다() {
        // given — 퀴즈 3개: ① 최신 EASY ② EASY 후 AGAIN(최신) ③ 미복습
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1", "노트",
                List.of(new QuizCommand("q1", "a1"), new QuizCommand("q2", "a2"),
                        new QuizCommand("q3", "a3"))).folder();
        folderRepository.save(folder);
        String mastered = folder.getQuizzes().get(0).getId();
        String regressed = folder.getQuizzes().get(1).getId();

        log(mastered, Grade.AGAIN, "2026-07-20T09:00:00Z");
        log(mastered, Grade.EASY, "2026-07-22T09:00:00Z");   // 최신 = EASY → 카운트
        log(regressed, Grade.EASY, "2026-07-20T09:00:00Z");
        log(regressed, Grade.AGAIN, "2026-07-22T09:00:00Z"); // 최신 = AGAIN → 제외

        // when
        List<FolderMasteredRow> rows = reader.masteredCountsByMember("member-1");

        // then
        assertThat(rows).containsExactly(new FolderMasteredRow(folder.getId(), 1L));
    }

    @Test
    void 삭제된_퀴즈는_진척도_계산에서_제외한다() {
        // given — EASY 채점 후 퀴즈 삭제
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1", "노트",
                List.of(new QuizCommand("q1", "a1"), new QuizCommand("q2", "a2"))).folder();
        folderRepository.save(folder);
        String removedId = folder.getQuizzes().get(0).getId();
        log(removedId, Grade.EASY, "2026-07-22T09:00:00Z");

        folder.removeQuiz(removedId);
        folderRepository.save(folder);

        // when
        List<FolderMasteredRow> rows = reader.masteredCountsByMember("member-1");

        // then
        assertThat(rows).isEmpty();
    }

    @Test
    void 타인의_폴더는_포함하지_않는다() {
        // given
        QuizFolder others = QuizFolder.create("member-2", SourceType.FILE, "file-2", "타인",
                List.of(new QuizCommand("q", "a"))).folder();
        folderRepository.save(others);
        log(others.getQuizzes().get(0).getId(), Grade.EASY, "2026-07-22T09:00:00Z");

        // when & then
        assertThat(reader.masteredCountsByMember("member-1")).isEmpty();
    }

    private void log(String quizId, Grade grade, String reviewedAt) {
        Instant at = Instant.parse(reviewedAt);
        logRepository.save(ReviewLog.of(quizId, grade, at, at));
        em.flush();
    }
}
