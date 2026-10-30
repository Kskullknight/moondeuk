package kr.moondeuk.api.push.reminder.repository;

import kr.moondeuk.api.push.reminder.repository.ReminderSegmentReader.LapsedReviewer;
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
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 리마인더 세그먼트 네이티브 SQL 회귀 테스트(DEV-626 선행).
 *
 * <p>{@code ReminderSchedulerTest} 는 FakeSegmentReader 를 쓰므로 실제 SQL 은 여기서만 검증된다.
 * quiz·review_log 에 컬럼이 추가돼도(V18) 이 조회 결과가 변하지 않아야 한다.
 * ReminderSegmentReaderImpl 은 AbstractPersistenceTest 의 공용 @Import 목록에 추가했다(컨텍스트 공유 규칙).
 */
class ReminderSegmentReaderImplTest extends AbstractPersistenceTest {

    // 전체 테스트는 MySQL 컨테이너 하나를 공유하고 API 테스트가 "지금" 가입·채점한 회원을 커밋해 남기므로,
    // 조회 창은 실제 시각과 겹치지 않는 과거(2020-01-05 KST 하루)로 고정하고 단언도 이 테스트가 심은 회원만 본다.
    static final Instant DAY_START = Instant.parse("2020-01-04T15:00:00Z"); // 2020-01-05 0시 KST
    static final Instant DAY_END = Instant.parse("2020-01-05T15:00:00Z");   // 2020-01-06 0시 KST
    static final Instant NOW = Instant.parse("2020-01-05T12:00:00Z");

    @Autowired
    ReminderSegmentReader reader;

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    ReviewCardRepository cardRepository;

    @Autowired
    ReviewLogRepository logRepository;

    @Autowired
    TestEntityManager em;

    @Nested
    class 복습_이탈_세그먼트 {

        @Test
        void 마지막_복습이_구간_안인_회원을_due_개수와_마지막_복습_시각과_함께_준다() {
            // given — A: 어제 복습 + due 카드 1개 / B: 오늘 복습(구간 밖)
            seedMember("m-a", Instant.parse("2019-12-01T00:00:00Z"));
            seedMember("m-b", Instant.parse("2019-12-01T00:00:00Z"));
            Instant reviewedA = Instant.parse("2020-01-05T03:00:00Z");
            String quizA = seedQuiz("m-a");
            saveCard(quizA, Instant.parse("2020-01-05T00:00:00Z")); // due <= NOW
            saveLog(quizA, reviewedA);
            String quizB = seedQuiz("m-b");
            saveCard(quizB, Instant.parse("2020-01-05T00:00:00Z"));
            saveLog(quizB, Instant.parse("2020-01-05T16:00:00Z"));
            em.flush();

            // when
            List<LapsedReviewer> result = reader.findLapsedReviewers(DAY_START, DAY_END, NOW);

            // then
            List<LapsedReviewer> a = result.stream().filter(r -> r.memberId().equals("m-a")).toList();
            assertThat(a).hasSize(1);
            assertThat(a.get(0).dueCount()).isEqualTo(1L);
            assertThat(a.get(0).lastReviewedAt()).isEqualTo(reviewedA);
            assertThat(result).extracting(LapsedReviewer::memberId).doesNotContain("m-b");
        }

        @Test
        void 삭제된_퀴즈의_카드는_due_개수에서_빠진다() {
            // given — 퀴즈 2개 모두 due, 그중 1개를 소프트 삭제
            seedMember("m-c", Instant.parse("2019-12-01T00:00:00Z"));
            QuizFolder folder = seedFolder("m-c", 2);
            String q0 = folder.getQuizzes().get(0).getId();
            String q1 = folder.getQuizzes().get(1).getId();
            saveCard(q0, Instant.parse("2020-01-05T00:00:00Z"));
            saveCard(q1, Instant.parse("2020-01-05T00:00:00Z"));
            saveLog(q0, Instant.parse("2020-01-05T03:00:00Z"));
            folder.removeQuiz(q1);
            folderRepository.save(folder);
            em.flush();

            // when
            List<LapsedReviewer> result = reader.findLapsedReviewers(DAY_START, DAY_END, NOW);

            // then
            List<LapsedReviewer> c = result.stream().filter(r -> r.memberId().equals("m-c")).toList();
            assertThat(c).hasSize(1);
            assertThat(c.get(0).dueCount()).isEqualTo(1L);
        }
    }

    @Nested
    class 가입_미생성_세그먼트 {

        @Test
        void 구간_안_가입자_중_예시_아닌_폴더가_없는_회원만_준다() {
            // given — C: 가입만 / D: 가입 + 폴더 생성 / E: 구간 밖 가입
            seedMember("m-c", Instant.parse("2020-01-05T01:00:00Z"));
            seedMember("m-d", Instant.parse("2020-01-05T01:00:00Z"));
            seedQuiz("m-d");
            seedMember("m-e", Instant.parse("2020-01-03T01:00:00Z"));
            em.flush();

            // when
            List<String> result = reader.findSignupTargets(DAY_START, DAY_END);

            // then
            assertThat(result).contains("m-c").doesNotContain("m-d", "m-e");
        }
    }

    // 회원 + 알림 가능 토큰(APNS_ALERT). 리마인더 공통 전제(탈퇴 아님·토큰 보유·수신 ON)를 만족시킨다.
    private void seedMember(String memberId, Instant createdAt) {
        em.getEntityManager().createNativeQuery(
                        "INSERT INTO member (member_id, provider, external_subject, email, onboard_completed, created_at) "
                                + "VALUES (:id, 'GOOGLE', :id, :email, 1, :createdAt)")
                .setParameter("id", memberId)
                .setParameter("email", memberId + "@test.local")
                .setParameter("createdAt", createdAt)
                .executeUpdate();
        em.getEntityManager().createNativeQuery(
                        "INSERT INTO push_token (token, member_id, platform, kind, updated_at) "
                                + "VALUES (:token, :id, 'IOS', 'APNS_ALERT', :updatedAt)")
                .setParameter("token", "token-" + memberId)
                .setParameter("id", memberId)
                .setParameter("updatedAt", createdAt)
                .executeUpdate();
    }

    private String seedQuiz(String memberId) {
        return seedFolder(memberId, 1).getQuizzes().get(0).getId();
    }

    private QuizFolder seedFolder(String memberId, int quizCount) {
        List<QuizCommand> commands = java.util.stream.IntStream.range(0, quizCount)
                .mapToObj(i -> new QuizCommand("q" + i, "a" + i, List.of("a" + i, "b" + i, "c" + i, "d" + i)))
                .toList();
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "노트", commands).folder();
        folderRepository.save(folder);
        return folder;
    }

    private void saveCard(String quizId, Instant dueAt) {
        cardRepository.save(ReviewCard.reconstitute(quizId, 5.0, 5.0, ReviewCardState.REVIEW, dueAt, null));
    }

    private void saveLog(String quizId, Instant reviewedAt) {
        logRepository.save(ReviewLog.of(quizId, Grade.GOOD, reviewedAt, reviewedAt));
    }
}
