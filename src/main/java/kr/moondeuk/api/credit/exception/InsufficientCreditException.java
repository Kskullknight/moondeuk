package kr.moondeuk.api.credit.exception;

import lombok.Getter;

@Getter
public class InsufficientCreditException extends RuntimeException {

    private final int balance;
    private final int requested;

    public InsufficientCreditException(int balance, int requested) {
        super("크레딧이 부족합니다. (잔액 %d, 필요 %d)".formatted(balance, requested));
        this.balance = balance;
        this.requested = requested;
    }
}
