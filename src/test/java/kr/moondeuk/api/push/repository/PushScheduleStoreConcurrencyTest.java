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
 * findById-후-remove라 동시 호출 시 낙관적 잠금 예외가 난다. 또 쓰기가 호출자
 * 트랜잭션에 합류해, 실패가 커밋 시점으로 미뤄져 채점까지 롤백시켰다.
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

    /** 호출자 트랜잭션이 롤백돼도 예약 쓰기는 살아남아야 한다 — 커밋 시점 분리(REQUIRES_NEW) 검증. */
    @Test
    void 호출자_트랜잭션이_롤백돼도_upsert는_이미_커밋돼_있다() {
        String memberId = UUID.randomUUID().toString();
        Instant due = Instant.now().plus(1, ChronoUnit.DAYS);

        TransactionTemplate outer = new TransactionTemplate(transactionManager);
        outer.executeWithoutResult(status -> {
            store.upsert(memberId, due);
            status.setRollbackOnly();   // 채점 트랜잭션 롤백 상황 재현
        });

        assertThat(countRows(memberId)).isEqualTo(1);
    }

    private Integer countRows(String memberId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM push_schedule WHERE member_id = ?", Integer.class, memberId);
    }
}
