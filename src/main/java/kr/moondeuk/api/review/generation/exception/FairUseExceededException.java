package kr.moondeuk.api.review.generation.exception;

// 일일 공정사용 한도 초과(2026-10 개편) — 토큰 상한 철폐 후 유일한 생성량 가드.
// 한도는 KST 자정에 리셋되는 "오늘 생성 시작한 파일 수" 기준이다(무료·프리미엄 공통).
public class FairUseExceededException extends RuntimeException {

    private final int limit;
    private final int used;
    private final int requested;

    public FairUseExceededException(int limit, int used, int requested) {
        super("오늘 생성할 수 있는 파일 수를 모두 사용했어요. 내일 다시 시도해 주세요.");
        this.limit = limit;
        this.used = used;
        this.requested = requested;
    }

    public int limit() {
        return limit;
    }

    public int used() {
        return used;
    }

    public int requested() {
        return requested;
    }
}
