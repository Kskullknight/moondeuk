package kr.moondeuk.api.credit.infrastructure.persistence;

import kr.moondeuk.api.credit.domain.MemberCredit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

// `balance` 컬럼 = 유효기간 없는(PURCHASED) 크레딧. 구버전 코드와 컬럼을 공유해야 하는 확장 단계라 이름을 바꾸지 않았다.
public interface MemberCreditJpaRepository extends JpaRepository<MemberCredit, String> {

    // 엔티티가 아닌 컬럼 투영으로 읽는다 — 증감이 전부 네이티브 UPDATE라 1차 캐시의 엔티티는 낡은 값일 수 있다.
    interface BalanceRow {

        int getSubscriptionBalance();

        int getPurchasedBalance();
    }

    @Query(value = """
            SELECT subscription_balance AS subscriptionBalance, balance AS purchasedBalance
            FROM member_credit WHERE member_id = :memberId
            """, nativeQuery = true)
    Optional<BalanceRow> findBalances(@Param("memberId") String memberId);

    // 잠금 읽기 — REPEATABLE READ 스냅샷을 우회해 최신 커밋 잔액을 읽고, 트랜잭션 끝까지 행을 잡는다.
    @Query(value = """
            SELECT subscription_balance AS subscriptionBalance, balance AS purchasedBalance
            FROM member_credit WHERE member_id = :memberId FOR UPDATE
            """, nativeQuery = true)
    Optional<BalanceRow> findBalancesForUpdate(@Param("memberId") String memberId);

    // 원자적 upsert — 행이 없으면 만들고, 있으면 버킷별로 더한다(음수 허용: 회수·소멸).
    @Modifying
    @Query(value = """
            INSERT INTO member_credit (member_id, subscription_balance, balance, updated_at)
            VALUES (:memberId, :subscription, :purchased, NOW(6))
            ON DUPLICATE KEY UPDATE subscription_balance = subscription_balance + :subscription,
                balance = balance + :purchased, updated_at = NOW(6)
            """, nativeQuery = true)
    void add(@Param("memberId") String memberId, @Param("subscription") int subscription,
             @Param("purchased") int purchased);

    // 버킷별 조건부 차감 — 두 버킷 모두 충분할 때만 한 문장으로 내린다. 영향 행 수로 성공 여부 판정.
    // purchased 를 쓰지 않는 차감(:purchased = 0)은 회수 부채로 음수인 purchased 잔액에 막히지 않는다.
    @Modifying
    @Query(value = """
            UPDATE member_credit
            SET subscription_balance = subscription_balance - :subscription,
                balance = balance - :purchased, updated_at = NOW(6)
            WHERE member_id = :memberId AND subscription_balance >= :subscription
              AND (:purchased = 0 OR balance >= :purchased)
            """, nativeQuery = true)
    int trySpend(@Param("memberId") String memberId, @Param("subscription") int subscription,
                 @Param("purchased") int purchased);

    // 회원 행에 배타 잠금을 건다(없으면 0으로 생성) — 자기 자신을 갱신하는 upsert 라 항상 X-lock 을 잡는다.
    // 같은 회원의 동시 적립·차감을 직렬화하는 용도.
    @Modifying
    @Query(value = """
            INSERT INTO member_credit (member_id, subscription_balance, balance, updated_at)
            VALUES (:memberId, 0, 0, NOW(6))
            ON DUPLICATE KEY UPDATE updated_at = NOW(6)
            """, nativeQuery = true)
    void lockRow(@Param("memberId") String memberId);
}
