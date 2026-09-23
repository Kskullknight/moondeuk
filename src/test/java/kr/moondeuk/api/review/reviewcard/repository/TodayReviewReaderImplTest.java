package kr.moondeuk.api.review.reviewcard.repository;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TodayReviewReaderImplTest extends AbstractPersistenceTest {

    // 조회 상한: 7/25 0시(모레, 배타적) — 연체 포함, 그 전 due 전부 (DEV-254)
    static final Instant END = Instant.parse("2026-07-25T00:00:00Z");

    @Autowired
    TodayReviewReader reader;

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    ReviewCardRepository cardRepository;

    @Autowired
    ReviewLogRepository logRepository;

    @Autowired
    TestEntityManager em;

    @Test
    void 상한_전의_카드를_연체_포함_due_오름차순으로_돌려주고_질문과_정답을_함께_준다() {
        // given — member-1 폴더에 퀴즈 4개, 카드 due: 어제(연체)/오늘/내일/모레(상한 밖)
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1", "폴더",
                List.of(new QuizCommand("q0", "a0", java.util.List.of("a0", "a0-b2", "a0-b3", "a0-b4")), new QuizCommand("q1", "a1", java.util.List.of("a1", "a1-b2", "a1-b3", "a1-b4")),
                        new QuizCommand("q2", "a2", java.util.List.of("a2", "a2-b2", "a2-b3", "a2-b4")), new QuizCommand("q3", "a3", java.util.List.of("a3", "a3-b2", "a3-b3", "a3-b4")))).folder();
        folderRepository.save(folder);
        List<String> ids = folder.getQuizzes().stream().map(q -> q.getId()).toList();
        saveCard(ids.get(0), Instant.parse("2026-07-22T12:00:00Z")); // 어제 — 연체, 포함
        saveCard(ids.get(1), Instant.parse("2026-07-24T09:00:00Z")); // 내일
        saveCard(ids.get(2), Instant.parse("2026-07-23T09:00:00Z")); // 오늘
        saveCard(ids.get(3), Instant.parse("2026-07-25T09:00:00Z")); // 모레 — 제외(상한 밖)

        // when
        List<TodayReviewRow> rows = reader.findDueBefore("member-1", END);

        // then — 연체·오늘·내일 3건, due 오름차순(연체 먼저)
        assertThat(rows).extracting(TodayReviewRow::quizId)
                .containsExactly(ids.get(0), ids.get(2), ids.get(1));
        assertThat(rows.get(1).question()).isEqualTo("q2");
        assertThat(rows.get(1).answer()).isEqualTo("a2");
        assertThat(rows.get(1).dueAt()).isEqualTo(Instant.parse("2026-07-23T09:00:00Z"));
    }

    @Test
    void 타인의_카드와_삭제된_폴더의_카드는_제외한다() {
        // given — 타인(member-2) 카드: 오늘 due
        QuizFolder others = QuizFolder.create("member-2", SourceType.FILE, "file-2", "타인폴더",
                List.of(new QuizCommand("q", "a", java.util.List.of("a", "a-b2", "a-b3", "a-b4")))).folder();
        folderRepository.save(others);
        saveCard(others.getQuizzes().get(0).getId(), Instant.parse("2026-07-23T09:00:00Z"));

        // 내(member-1) 카드지만 폴더가 삭제됨: 오늘 due
        QuizFolder mine = QuizFolder.create("member-1", SourceType.FILE, "file-3", "삭제될폴더",
                List.of(new QuizCommand("q", "a", java.util.List.of("a", "a-b2", "a-b3", "a-b4")))).folder();
        folderRepository.save(mine);
        saveCard(mine.getQuizzes().get(0).getId(), Instant.parse("2026-07-23T09:00:00Z"));
        markFolderDeleted(mine.getId());

        // when
        List<TodayReviewRow> rows = reader.findDueBefore("member-1", END);

        // then
        assertThat(rows).isEmpty();
    }

    @Test
    void 비활성화된_폴더의_카드는_제외한다() {
        // given — 오늘 due 카드가 있는 폴더를 비활성화
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-5", "비활성폴더",
                List.of(new QuizCommand("q", "a", java.util.List.of("a", "a-b2", "a-b3", "a-b4")))).folder();
        folderRepository.save(folder);
        saveCard(folder.getQuizzes().get(0).getId(), Instant.parse("2026-07-23T09:00:00Z"));

        folder.deactivate();
        folderRepository.save(folder);

        // when
        List<TodayReviewRow> rows = reader.findDueBefore("member-1", END);

        // then
        assertThat(rows).isEmpty();
    }

    @Test
    void 삭제된_퀴즈의_카드는_제외한다() {
        // given — 퀴즈 2개 중 1개를 soft-delete, 카드는 둘 다 오늘 due
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-4", "폴더",
                List.of(new QuizCommand("남는 퀴즈", "a", java.util.List.of("a", "a-b2", "a-b3", "a-b4")), new QuizCommand("지운 퀴즈", "a", java.util.List.of("a", "a-b2", "a-b3", "a-b4")))).folder();
        folderRepository.save(folder);
        String keptId = folder.getQuizzes().get(0).getId();
        String removedId = folder.getQuizzes().get(1).getId();
        saveCard(keptId, Instant.parse("2026-07-23T09:00:00Z"));
        saveCard(removedId, Instant.parse("2026-07-23T09:00:00Z"));

        folder.removeQuiz(removedId);
        folderRepository.save(folder);

        // when
        List<TodayReviewRow> rows = reader.findDueBefore("member-1", END);

        // then — 삭제된 퀴즈의 카드는 대기열에서 빠진다
        assertThat(rows).extracting(TodayReviewRow::quizId).containsExactly(keptId);
    }

    @Test
    void 보기_목록을_저장_순서대로_싣고_GOOD_정답_횟수만_집계한다() {
        // given — 퀴즈 2개: q0 는 GOOD 1회 + AGAIN 1회, q1 은 미채점
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-6", "폴더",
                List.of(new QuizCommand("q0", "a0", java.util.List.of("a0", "b0", "c0", "d0")),
                        new QuizCommand("q1", "a1", java.util.List.of("a1", "b1", "c1", "d1")))).folder();
        folderRepository.save(folder);
        String graded = folder.getQuizzes().get(0).getId();
        String fresh = folder.getQuizzes().get(1).getId();
        saveCard(graded, Instant.parse("2026-07-23T09:00:00Z"));
        saveCard(fresh, Instant.parse("2026-07-23T10:00:00Z"));
        Instant at = Instant.parse("2026-07-22T09:00:00Z");
        logRepository.save(ReviewLog.of(graded, Grade.GOOD, at, at));
        logRepository.save(ReviewLog.of(graded, Grade.AGAIN, at, at.plusSeconds(60)));
        em.flush();

        // when
        List<TodayReviewRow> rows = reader.findDueBefore("member-1", END);

        // then — 보기는 저장 순서 그대로(DEV-412 — 저장 순서는 생성 시 셔플됨, DEV-420),
        // 정답 횟수는 GOOD 만 group-by 집계 — 오답(AGAIN)은 세지 않는다(DEV-482)
        assertThat(rows).extracting(TodayReviewRow::quizId).containsExactly(graded, fresh);
        assertThat(rows.get(0).choices())
                .containsExactlyElementsOf(folder.getQuizzes().get(0).getChoices());
        assertThat(rows.get(0).gradedCount()).isEqualTo(1L);
        assertThat(rows.get(1).choices())
                .containsExactlyElementsOf(folder.getQuizzes().get(1).getChoices());
        assertThat(rows.get(1).gradedCount()).isZero();
    }

    @Test
    void 정답_횟수는_GOOD_만_세고_AGAIN_HARD_EASY_는_세지_않는다() {
        // given — 전환 경계값(DEV-482): q0 는 GOOD 2회 + AGAIN 1회(→ 2, 회상형 경계),
        // q1 은 GOOD 1회 + AGAIN 2회(→ 1, 객관식 유지), q2 는 HARD·EASY 만(→ 0)
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-7", "폴더",
                List.of(new QuizCommand("q0", "a0", java.util.List.of("a0", "b0", "c0", "d0")),
                        new QuizCommand("q1", "a1", java.util.List.of("a1", "b1", "c1", "d1")),
                        new QuizCommand("q2", "a2", java.util.List.of("a2", "b2", "c2", "d2")))).folder();
        folderRepository.save(folder);
        String twice = folder.getQuizzes().get(0).getId();
        String once = folder.getQuizzes().get(1).getId();
        String never = folder.getQuizzes().get(2).getId();
        saveCard(twice, Instant.parse("2026-07-23T09:00:00Z"));
        saveCard(once, Instant.parse("2026-07-23T10:00:00Z"));
        saveCard(never, Instant.parse("2026-07-23T11:00:00Z"));
        Instant at = Instant.parse("2026-07-22T09:00:00Z");
        logRepository.save(ReviewLog.of(twice, Grade.GOOD, at, at));
        logRepository.save(ReviewLog.of(twice, Grade.AGAIN, at, at.plusSeconds(60)));
        logRepository.save(ReviewLog.of(twice, Grade.GOOD, at, at.plusSeconds(120)));
        logRepository.save(ReviewLog.of(once, Grade.AGAIN, at, at));
        logRepository.save(ReviewLog.of(once, Grade.GOOD, at, at.plusSeconds(60)));
        logRepository.save(ReviewLog.of(once, Grade.AGAIN, at, at.plusSeconds(120)));
        logRepository.save(ReviewLog.of(never, Grade.HARD, at, at));
        logRepository.save(ReviewLog.of(never, Grade.EASY, at, at.plusSeconds(60)));
        em.flush();

        // when
        List<TodayReviewRow> rows = reader.findDueBefore("member-1", END);

        // then
        assertThat(rows).extracting(TodayReviewRow::quizId).containsExactly(twice, once, never);
        assertThat(rows.get(0).gradedCount()).isEqualTo(2L);
        assertThat(rows.get(1).gradedCount()).isEqualTo(1L);
        assertThat(rows.get(2).gradedCount()).isZero();
    }

    // 반복 모드(잠금화면 연습 큐) 1단계: due 와 무관하게 활성 카드 id 전부 — 미래 due 도 포함
    @Test
    void findActiveQuizIds_는_due_와_무관하게_활성_카드_id_전부를_주고_비활성_폴더는_제외한다() {
        // given — 활성 폴더: 연체/오늘/한 달 뒤 due 각 1건, 비활성 폴더: 오늘 due 1건
        QuizFolder active = QuizFolder.create("member-1", SourceType.FILE, "file-8", "활성폴더",
                List.of(new QuizCommand("q0", "a0", java.util.List.of("a0", "b0", "c0", "d0")),
                        new QuizCommand("q1", "a1", java.util.List.of("a1", "b1", "c1", "d1")),
                        new QuizCommand("q2", "a2", java.util.List.of("a2", "b2", "c2", "d2")))).folder();
        folderRepository.save(active);
        List<String> ids = active.getQuizzes().stream().map(q -> q.getId()).toList();
        saveCard(ids.get(0), Instant.parse("2026-07-22T12:00:00Z")); // 연체
        saveCard(ids.get(1), Instant.parse("2026-07-23T09:00:00Z")); // 오늘
        saveCard(ids.get(2), Instant.parse("2026-08-23T09:00:00Z")); // 한 달 뒤 — today 는 제외, practice 는 포함

        QuizFolder inactive = QuizFolder.create("member-1", SourceType.FILE, "file-9", "비활성폴더",
                List.of(new QuizCommand("q9", "a9", java.util.List.of("a9", "b9", "c9", "d9")))).folder();
        folderRepository.save(inactive);
        saveCard(inactive.getQuizzes().get(0).getId(), Instant.parse("2026-07-23T09:00:00Z"));
        inactive.deactivate();
        folderRepository.save(inactive);

        // 타인(member-2)의 카드 — 회원 스코프 제외
        QuizFolder others = QuizFolder.create("member-2", SourceType.FILE, "file-11", "타인폴더",
                List.of(new QuizCommand("q10", "a10", java.util.List.of("a10", "b10", "c10", "d10")))).folder();
        folderRepository.save(others);
        saveCard(others.getQuizzes().get(0).getId(), Instant.parse("2026-07-23T09:00:00Z"));

        // 삭제된 폴더의 카드 — 제외
        QuizFolder deletedFolder = QuizFolder.create("member-1", SourceType.FILE, "file-12", "삭제될폴더",
                List.of(new QuizCommand("q11", "a11", java.util.List.of("a11", "b11", "c11", "d11")))).folder();
        folderRepository.save(deletedFolder);
        saveCard(deletedFolder.getQuizzes().get(0).getId(), Instant.parse("2026-07-23T09:00:00Z"));
        markFolderDeleted(deletedFolder.getId());

        // 소프트 삭제된 퀴즈의 카드 — 제외
        QuizFolder withRemovedQuiz = QuizFolder.create("member-1", SourceType.FILE, "file-13", "폴더",
                List.of(new QuizCommand("q12", "a12", java.util.List.of("a12", "b12", "c12", "d12")))).folder();
        folderRepository.save(withRemovedQuiz);
        String removedQuizId = withRemovedQuiz.getQuizzes().get(0).getId();
        saveCard(removedQuizId, Instant.parse("2026-07-23T09:00:00Z"));
        withRemovedQuiz.removeQuiz(removedQuizId);
        folderRepository.save(withRemovedQuiz);

        // when
        List<String> activeIds = reader.findActiveQuizIds("member-1");

        // then — 활성 폴더 3건 전부(미래 due 포함), 비활성 폴더·타인 카드·삭제된 폴더·소프트삭제 퀴즈는 제외
        assertThat(activeIds).containsExactlyInAnyOrderElementsOf(ids);
    }

    // 반복 모드 연습 큐 2단계: 요청한 id 들만 보기·정답 횟수까지 채워 돌려준다.
    @Test
    void findActiveByQuizIds_는_요청한_id_의_카드에_보기와_정답_횟수를_채운다() {
        // given — 활성 폴더에 카드 2건, due 는 무관
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-10", "폴더",
                List.of(new QuizCommand("q0", "a0", java.util.List.of("a0", "b0", "c0", "d0")),
                        new QuizCommand("q1", "a1", java.util.List.of("a1", "b1", "c1", "d1")))).folder();
        folderRepository.save(folder);
        List<String> ids = folder.getQuizzes().stream().map(q -> q.getId()).toList();
        saveCard(ids.get(0), Instant.parse("2026-07-22T12:00:00Z"));
        saveCard(ids.get(1), Instant.parse("2026-08-23T09:00:00Z"));

        // when
        List<TodayReviewRow> rows = reader.findActiveByQuizIds("member-1", ids);

        // then — 요청한 2건 모두, 질문·보기·정답 횟수가 채워진다
        assertThat(rows).extracting(TodayReviewRow::quizId).containsExactlyInAnyOrderElementsOf(ids);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.choices()).hasSize(4);
            assertThat(row.gradedCount()).isZero();
        });
        assertThat(rows).extracting(TodayReviewRow::question).containsExactlyInAnyOrder("q0", "q1");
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
