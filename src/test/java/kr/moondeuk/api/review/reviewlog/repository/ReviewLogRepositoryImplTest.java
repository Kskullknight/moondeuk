package kr.moondeuk.api.review.reviewlog.repository;

import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.springframework.context.annotation.Import;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import(ReviewLogRepositoryImpl.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ReviewLogRepositoryImplTest extends AbstractIntegrationTest {

    @Autowired
    ReviewLogRepository repository;

    @Autowired
    ReviewLogJpaRepository jpa;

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
}
