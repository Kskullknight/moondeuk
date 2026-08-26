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
}
