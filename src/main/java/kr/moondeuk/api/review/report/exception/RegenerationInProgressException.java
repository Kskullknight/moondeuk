package kr.moondeuk.api.review.report.exception;

// 이 폴더의 재생성이 이미 진행 중이다 — 409 REGENERATION_IN_PROGRESS. activeJobId 로 기존 잡을 이어 폴링한다.
public class RegenerationInProgressException extends RuntimeException {

    private final String activeJobId;

    public RegenerationInProgressException(String activeJobId) {
        super("이미 재생성이 진행 중입니다: " + activeJobId);
        this.activeJobId = activeJobId;
    }

    public String activeJobId() {
        return activeJobId;
    }
}
