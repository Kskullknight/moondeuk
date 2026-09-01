package kr.moondeuk.api.credit.api.dto;

import kr.moondeuk.api.credit.domain.CreditTransaction;

import java.time.Instant;
import java.util.List;

public record CreditHistoryResponse(int balance, List<Item> transactions) {

    public record Item(String type, int amount, Instant occurredAt) {

        static Item from(CreditTransaction transaction) {
            return new Item(transaction.getType().name(), transaction.getAmount(), transaction.getCreatedAt());
        }
    }

    public static CreditHistoryResponse of(int balance, List<CreditTransaction> transactions) {
        return new CreditHistoryResponse(balance, transactions.stream().map(Item::from).toList());
    }
}
