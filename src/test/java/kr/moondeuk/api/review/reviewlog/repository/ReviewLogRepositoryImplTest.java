package kr.moondeuk.api.review.reviewlog.repository;

import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.reviewlog.domain.ReviewSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import kr.moondeuk.api.support.AbstractPersistenceTest;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewLogRepositoryImplTest extends AbstractPersistenceTest {

    @Autowired
    ReviewLogRepository repository;

    @Autowired
    ReviewLogJpaRepository jpa;

    @Autowired
    TestEntityManager em;

    @Test
    void 복습로그를_저장하면_필드가_보존된다() {
        // given — 원래 due(7/20)로부터 3일 밀려(7/23) 풂
        ReviewLog log = ReviewLog.of("quiz-1", Grade.HARD,
                Instant.parse("2026-07-20T00:00:00Z"), Instant.parse("2026-07-23T00:00:00Z"));

        // when
        repository.save(log);

        // then
        ReviewLogJpaEntity found = jpa.findById(log.getId()).orElseThrow();
        assertThat(found.quizId).isEqualTo("quiz-1");
        assertThat(found.grade).isEqualTo(Grade.HARD);
        assertThat(found.overdueDays).isEqualTo(3);
        assertThat(found.reviewedAt).isEqualTo(Instant.parse("2026-07-23T00:00:00Z"));
    }

    // DEV-626: 리포트용 selected_choice·source 라운드트립. 기존 of() 경로와 V18 이전 행은 둘 다 null.
    @Test
    void 고른_보기와_푼_곳을_저장하면_그대로_복원된다() {
        // given — 보기 원문은 quiz_choices.choice 상한(2000자)까지 들어간다
        String longChoice = "보".repeat(2000);
        ReviewLog log = ReviewLog.of("quiz-2", Grade.AGAIN,
                Instant.parse("2026-10-19T00:00:00Z"), Instant.parse("2026-10-19T01:00:00Z"),
                longChoice, ReviewSource.LOCKSCREEN);

        // when
        repository.save(log);
        em.flush();
        em.clear();

        // then
        ReviewLogJpaEntity found = jpa.findById(log.getId()).orElseThrow();
        assertThat(found.selectedChoice).isEqualTo(longChoice);
        assertThat(found.source).isEqualTo(ReviewSource.LOCKSCREEN);
    }

    @Test
    void 기존_채점_경로는_고른_보기와_푼_곳이_null_이다() {
        // given
        ReviewLog log = ReviewLog.of("quiz-3", Grade.GOOD,
                Instant.parse("2026-10-19T00:00:00Z"), Instant.parse("2026-10-19T01:00:00Z"));

        // when
        repository.save(log);
        em.flush();
        em.clear();

        // then
        ReviewLogJpaEntity found = jpa.findById(log.getId()).orElseThrow();
        assertThat(found.selectedChoice).isNull();
        assertThat(found.source).isNull();
    }

    @Test
    void V18_이전_구_컬럼_목록으로_들어온_행도_읽힌다() {
        // given — 블루/그린 창의 구버전 INSERT
        em.getEntityManager().createNativeQuery(
                        "INSERT INTO review_log (id, quiz_id, grade, overdue_days, reviewed_at)"
                                + " VALUES ('log-old', 'quiz-4', 'HARD', 1, '2026-10-19 00:00:00')")
                .executeUpdate();
        em.clear();

        // when
        ReviewLogJpaEntity found = jpa.findById("log-old").orElseThrow();

        // then
        assertThat(found.grade).isEqualTo(Grade.HARD);
        assertThat(found.selectedChoice).isNull();
        assertThat(found.source).isNull();
    }
}
