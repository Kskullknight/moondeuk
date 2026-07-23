package kr.moondeuk.api.review.reviewcard.repository;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepositoryImpl;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import({TodayReviewReaderImpl.class, QuizFolderRepositoryImpl.class, ReviewCardRepositoryImpl.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class TodayReviewReaderImplTest extends AbstractIntegrationTest {

    // 조회 창: 7/23 0시 ~ 7/25 0시(모레, 배타적) = "오늘·내일"
    static final Instant START = Instant.parse("2026-07-23T00:00:00Z");
    static final Instant END = Instant.parse("2026-07-25T00:00:00Z");

    @Autowired
    TodayReviewReader reader;

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    ReviewCardRepository cardRepository;

    @Autowired
    TestEntityManager em;

    @Test
    void 창_안의_카드만_due_오름차순으로_돌려주고_질문과_정답을_함께_준다() {
        // given — member-1 폴더에 퀴즈 4개, 카드 due: 어제/오늘/내일/모레(창 밖)
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1", "폴더",
                List.of(new QuizCommand("q0", "a0"), new QuizCommand("q1", "a1"),
                        new QuizCommand("q2", "a2"), new QuizCommand("q3", "a3"))).folder();
        folderRepository.save(folder);
        List<String> ids = folder.getQuizzes().stream().map(q -> q.getId()).toList();
        saveCard(ids.get(0), Instant.parse("2026-07-22T12:00:00Z")); // 어제 — 제외(연체)
        saveCard(ids.get(1), Instant.parse("2026-07-24T09:00:00Z")); // 내일
        saveCard(ids.get(2), Instant.parse("2026-07-23T09:00:00Z")); // 오늘
        saveCard(ids.get(3), Instant.parse("2026-07-25T09:00:00Z")); // 모레 — 제외(창 밖)

        // when
        List<TodayReviewRow> rows = reader.findDueBetween("member-1", START, END);

        // then — 오늘·내일 2건, due 오름차순(오늘 먼저)
        assertThat(rows).extracting(TodayReviewRow::quizId)
                .containsExactly(ids.get(2), ids.get(1));
        assertThat(rows.get(0).question()).isEqualTo("q2");
        assertThat(rows.get(0).answer()).isEqualTo("a2");
        assertThat(rows.get(0).dueAt()).isEqualTo(Instant.parse("2026-07-23T09:00:00Z"));
    }

    @Test
    void 타인의_카드와_삭제된_폴더의_카드는_제외한다() {
        // given — 타인(member-2) 카드: 오늘 due
        QuizFolder others = QuizFolder.create("member-2", SourceType.FILE, "file-2", "타인폴더",
                List.of(new QuizCommand("q", "a"))).folder();
        folderRepository.save(others);
        saveCard(others.getQuizzes().get(0).getId(), Instant.parse("2026-07-23T09:00:00Z"));

        // 내(member-1) 카드지만 폴더가 삭제됨: 오늘 due
        QuizFolder mine = QuizFolder.create("member-1", SourceType.FILE, "file-3", "삭제될폴더",
                List.of(new QuizCommand("q", "a"))).folder();
        folderRepository.save(mine);
        saveCard(mine.getQuizzes().get(0).getId(), Instant.parse("2026-07-23T09:00:00Z"));
        markFolderDeleted(mine.getId());

        // when
        List<TodayReviewRow> rows = reader.findDueBetween("member-1", START, END);

        // then
        assertThat(rows).isEmpty();
    }

    @Test
    void 비활성화된_폴더의_카드는_제외한다() {
        // given — 오늘 due 카드가 있는 폴더를 비활성화
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-5", "비활성폴더",
                List.of(new QuizCommand("q", "a"))).folder();
        folderRepository.save(folder);
        saveCard(folder.getQuizzes().get(0).getId(), Instant.parse("2026-07-23T09:00:00Z"));

        folder.deactivate();
        folderRepository.save(folder);

        // when
        List<TodayReviewRow> rows = reader.findDueBetween("member-1", START, END);

        // then
        assertThat(rows).isEmpty();
    }

    @Test
    void 삭제된_퀴즈의_카드는_제외한다() {
        // given — 퀴즈 2개 중 1개를 soft-delete, 카드는 둘 다 오늘 due
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-4", "폴더",
                List.of(new QuizCommand("남는 퀴즈", "a"), new QuizCommand("지운 퀴즈", "a"))).folder();
        folderRepository.save(folder);
        String keptId = folder.getQuizzes().get(0).getId();
        String removedId = folder.getQuizzes().get(1).getId();
        saveCard(keptId, Instant.parse("2026-07-23T09:00:00Z"));
        saveCard(removedId, Instant.parse("2026-07-23T09:00:00Z"));

        folder.removeQuiz(removedId);
        folderRepository.save(folder);

        // when
        List<TodayReviewRow> rows = reader.findDueBetween("member-1", START, END);

        // then — 삭제된 퀴즈의 카드는 대기열에서 빠진다
        assertThat(rows).extracting(TodayReviewRow::quizId).containsExactly(keptId);
    }

    private void saveCard(String quizId, Instant dueAt) {
        cardRepository.save(ReviewCard.reconstitute(quizId, null, null,
                ReviewCardState.LEARNING, dueAt, null));
    }

    private void markFolderDeleted(String folderId) {
        em.getEntityManager()
                .createQuery("update QuizFolderJpaEntity f set f.deleted = true where f.id = :id")
                .setParameter("id", folderId)
                .executeUpdate();
        em.flush();
        em.clear();
    }
}
