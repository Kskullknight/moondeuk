package kr.moondeuk.api.billing.exception;

import lombok.Getter;

// 쿼터 초과는 구독 회원에게만 발생한다 — premium 필드 불필요(DEV-432).
@Getter
public class GenerationQuotaExceededException extends RuntimeException {

    private final int used;
    private final int limit;
    private final int requested;

    public GenerationQuotaExceededException(int used, int limit, int requested) {
        super("이번 달 파일 생성 한도를 초과합니다. (사용 %d + 요청 %d > 한도 %d)"
                .formatted(used, requested, limit));
        this.used = used;
        this.limit = limit;
        this.requested = requested;
    }
}
