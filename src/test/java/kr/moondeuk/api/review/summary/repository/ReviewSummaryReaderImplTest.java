package kr.moondeuk.api.review.summary.repository;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

// 홈 요약(DEV-421) 읽기 모델. due 는 오늘의 복습 큐와 같은 활성 필터를 쓰고,
// 채점 기록(reviewedQuizIds/reviewedAt)은 이미 한 일이므로 퀴즈가 삭제돼도 남는다.
class ReviewSummaryReaderImplTest extends AbstractPersistenceTest {

    static final Instant END = Instant.parse("2026-08-11T15:00:00Z");   // 내일 0시 KST
    static final Instant SINCE = Instant.parse("2026-08-10T15:00:00Z"); // 오늘 0시 KST

    @Autowired
    ReviewSummaryReader reader;

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    ReviewCardRepository cardRepository;

    @Autowired
    ReviewLogRepository logRepository;

    @Autowired
    TestEntityManager em;

    @Test
    void due_퀴즈는_연체_포함_상한_미만만_조회한다() {
        // given — 연체 1, 오늘 due 1, 내일 이후 due 1
        QuizFolder folder = folder("member-1", 3);
        List<String> ids = quizIds(folder);
        saveCard(ids.get(0), Instant.parse("2026-08-01T00:00:00Z")); // 연체
        saveCard(ids.get(1), Instant.parse("2026-08-11T03:00:00Z")); // 오늘
        saveCard(ids.get(2), Instant.parse("2026-08-12T03:00:00Z")); // 내일 — 제외

        // when & then
        assertThat(reader.dueQuizIds("member-1", END))
                .containsExactlyInAnyOrder(ids.get(0), ids.get(1));
    }

    @Test
    void 삭제된_퀴즈와_타인의_카드는_due에서_제외한다() {
        // given
        QuizFolder folder = folder("member-1", 2);
        List<String> ids = quizIds(folder);
        saveCard(ids.get(0), Instant.parse("2026-08-01T00:00:00Z"));
        saveCard(ids.get(1), Instant.parse("2026-08-01T00:00:00Z"));
        folder.removeQuiz(ids.get(1));
        folderRepository.save(folder);

        QuizFolder others = folder("member-2", 1);
        saveCard(quizIds(others).get(0), Instant.parse("2026-08-01T00:00:00Z"));

        // when & then
        assertThat(reader.dueQuizIds("member-1", END)).containsExactly(ids.get(0));
    }

    @Test
    void 채점_퀴즈는_distinct로_since_이후만_조회한다() {
        // given — q0 오늘 2회 채점(1건으로), q1 어제 채점(제외)
        QuizFolder folder = folder("member-1", 2);
        List<String> ids = quizIds(folder);
        saveLog(ids.get(0), Instant.parse("2026-08-10T16:00:00Z"));
        saveLog(ids.get(0), Instant.parse("2026-08-11T01:00:00Z"));
        saveLog(ids.get(1), Instant.parse("2026-08-10T03:00:00Z")); // since 이전

        // when & then
        assertThat(reader.reviewedQuizIds("member-1", SINCE)).containsExactly(ids.get(0));
    }

    @Test
    void 채점_기록은_퀴즈가_삭제돼도_남고_타인은_제외한다() {
        // given — 채점 후 퀴즈 삭제
        QuizFolder folder = folder("member-1", 1);
        String removedId = quizIds(folder).get(0);
        saveLog(removedId, Instant.parse("2026-08-11T01:00:00Z"));
        folder.removeQuiz(removedId);
        folderRepository.save(folder);

        QuizFolder others = folder("member-2", 1);
        saveLog(quizIds(others).get(0), Instant.parse("2026-08-11T01:00:00Z"));

        // when & then
        assertThat(reader.reviewedQuizIds("member-1", SINCE)).containsExactly(removedId);
    }

    @Test
    void 채점_시각은_since_이후를_그대로_반환한다() {
        // given
        QuizFolder folder = folder("member-1", 1);
        String quizId = quizIds(folder).get(0);
        Instant included = Instant.parse("2026-08-11T01:00:00Z");
        saveLog(quizId, included);
        saveLog(quizId, Instant.parse("2026-08-01T01:00:00Z")); // since 이전

        // when & then
        assertThat(reader.reviewedAt("member-1", SINCE)).containsExactly(included);
    }

    private QuizFolder folder(String memberId, int quizCount) {
        List<QuizCommand> commands = IntStream.range(0, quizCount)
                .mapToObj(i -> new QuizCommand("q" + i, "a" + i,
                        List.of("a" + i, "b" + i, "c" + i, "d" + i)))
                .toList();
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "노트", commands).folder();
        folderRepository.save(folder);
        return folder;
    }

    private List<String> quizIds(QuizFolder folder) {
        return folder.getQuizzes().stream().map(q -> q.getId()).toList();
    }

    private void saveCard(String quizId, Instant dueAt) {
        cardRepository.save(ReviewCard.reconstitute(quizId, 5.0, 5.0, ReviewCardState.REVIEW, dueAt, null));
        em.flush();
    }

    private void saveLog(String quizId, Instant reviewedAt) {
        logRepository.save(ReviewLog.of(quizId, Grade.GOOD, reviewedAt, reviewedAt));
        em.flush();
    }
}
