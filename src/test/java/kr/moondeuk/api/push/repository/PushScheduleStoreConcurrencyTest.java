package kr.moondeuk.api.push.repository;

import kr.moondeuk.api.support.AbstractConcurrencyIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DEV-536: push_schedule 쓰기의 동시성·트랜잭션 경계.
 *
 * <p>upsert가 SELECT-후-INSERT(merge)라 동시 호출 시 PK 중복이 나고, delete가
 * findById-후-remove라 동시 호출 시 낙관적 잠금 예외가 난다. 원자적 upsert·벌크 삭제로 고쳤다.
 *
 * <p>트랜잭션 경계는 DEV-609 에서 바뀌었다: REQUIRES_NEW 대신 REQUIRED 로 두고, 채점은 호출자가
 * 커밋 뒤 트랜잭션 밖에서 부른다({@code ReviewCompletionPoolContentionTest}).
 */
class PushScheduleStoreConcurrencyTest extends AbstractConcurrencyIntegrationTest {

    @Autowired
    PushScheduleStore store;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Test
    void 같은_멤버_동시_upsert는_예외_없이_한_행으로_수렴한다() throws Exception {
        String memberId = UUID.randomUUID().toString();
        Instant due = Instant.now().plus(1, ChronoUnit.DAYS);

        List<Throwable> failures = runConcurrently(2, () -> store.upsert(memberId, due));

        assertThat(failures).isEmpty();
        assertThat(countRows(memberId)).isEqualTo(1);
    }

    @Test
    void 같은_멤버_동시_delete는_예외_없이_처리된다() throws Exception {
        String memberId = UUID.randomUUID().toString();
        store.upsert(memberId, Instant.now().plus(1, ChronoUnit.DAYS));

        List<Throwable> failures = runConcurrently(2, () -> store.delete(memberId));

        assertThat(failures).isEmpty();
        assertThat(countRows(memberId)).isEqualTo(0);
    }

    /**
     * 호출자 트랜잭션 안에서 부르면 합류한다(DEV-609) — 예전 REQUIRES_NEW 는 커밋을 분리하는 대신
     * 커넥션을 하나 더 요구해 채점 경로를 교착시켰다. 채점은 커밋 뒤 트랜잭션 밖에서 부르고,
     * {@code MemberPurgeService} 처럼 합류하는 경우엔 호출자와 함께 되돌아가는 것이 의도.
     */
    @Test
    void 호출자_트랜잭션에_합류하므로_호출자가_롤백되면_upsert도_함께_되돌아간다() {
        String memberId = UUID.randomUUID().toString();
        Instant due = Instant.now().plus(1, ChronoUnit.DAYS);

        TransactionTemplate outer = new TransactionTemplate(transactionManager);
        outer.executeWithoutResult(status -> {
            store.upsert(memberId, due);
            status.setRollbackOnly();
        });

        assertThat(countRows(memberId)).isEqualTo(0);
    }

    /** 트랜잭션 밖에서 부르면 자기 트랜잭션으로 바로 커밋된다 — 채점 뒤 컨트롤러가 부르는 경로. */
    @Test
    void 트랜잭션_밖에서_부르면_즉시_커밋된다() {
        String memberId = UUID.randomUUID().toString();

        store.upsert(memberId, Instant.now().plus(1, ChronoUnit.DAYS));

        assertThat(countRows(memberId)).isEqualTo(1);
    }

    private Integer countRows(String memberId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM push_schedule WHERE member_id = ?", Integer.class, memberId);
    }
}
