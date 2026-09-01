package kr.moondeuk.api.credit.infrastructure.persistence;

import kr.moondeuk.api.credit.domain.MemberCredit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface MemberCreditJpaRepository extends JpaRepository<MemberCredit, String> {

    @Query("select c.balance from MemberCredit c where c.memberId = :memberId")
    Optional<Integer> findBalance(@Param("memberId") String memberId);

    // MySQL 전용 원자적 upsert — 이벤트 리스너 동시 실행에도 갱신 유실이 없어야 한다.
    @Modifying
    @Query(value = """
            INSERT INTO member_credit (member_id, balance, updated_at)
            VALUES (:memberId, :amount, NOW(6))
            ON DUPLICATE KEY UPDATE balance = balance + :amount, updated_at = NOW(6)
            """, nativeQuery = true)
    void add(@Param("memberId") String memberId, @Param("amount") int amount);

    // 조건부 차감 — 잔액이 부족하면 0행 갱신(음수 잔액 불가)
    @Modifying
    @Query(value = """
            UPDATE member_credit SET balance = balance - :amount, updated_at = NOW(6)
            WHERE member_id = :memberId AND balance >= :amount
            """, nativeQuery = true)
    int trySpend(@Param("memberId") String memberId, @Param("amount") int amount);

    // 회원 행에 배타 잠금 — 잔액은 그대로 두고(+0) 행 X-lock 만 획득한다. 행이 없으면 0으로 생성.
    // ON DUPLICATE KEY UPDATE 는 매칭된 행을 배타 잠금하고 트랜잭션 종료까지 유지하므로,
    // 이후 상한 count 는 앞선 트랜잭션의 커밋 결과를 반영한다(검사-후-지급 race 차단).
    @Modifying
    @Query(value = """
            INSERT INTO member_credit (member_id, balance, updated_at)
            VALUES (:memberId, 0, NOW(6))
            ON DUPLICATE KEY UPDATE updated_at = NOW(6)
            """, nativeQuery = true)
    void lockRow(@Param("memberId") String memberId);
}
