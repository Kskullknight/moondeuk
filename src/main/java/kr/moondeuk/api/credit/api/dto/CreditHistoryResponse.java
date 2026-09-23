package kr.moondeuk.api.credit.api.dto;

import kr.moondeuk.api.credit.domain.CreditTransaction;

import java.time.Instant;
import java.util.List;

// balance: 종전 의미 그대로 유효기간 없는 크레딧 잔액 — 구버전 앱이 월쿼터 게이지 옆에 이 값을 그린다(DEV-518 하위 호환).
// 구독 크레딧을 포함한 버킷별 잔액은 entitlement 응답의 credit 이 단일 조회점이다.
public record CreditHistoryResponse(int balance, List<Item> transactions) {

    // bucket: SUBSCRIPTION(구독 크레딧) | PURCHASED(유효기간 없는 크레딧)
    public record Item(String type, String bucket, int amount, Instant occurredAt) {

        static Item from(CreditTransaction transaction) {
            return new Item(transaction.getType().name(), transaction.getBucket().name(),
                    transaction.getAmount(), transaction.getCreatedAt());
        }
    }

    public static CreditHistoryResponse of(int balance, List<CreditTransaction> transactions) {
        return new CreditHistoryResponse(balance, transactions.stream().map(Item::from).toList());
    }
}
