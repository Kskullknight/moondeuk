package kr.moondeuk.api.review.report.exception;

// 재생성 권한이 없다(무료 체험 소진·다른 리포트) — 403 PREMIUM_REQUIRED.
public class RegenerationPremiumRequiredException extends RuntimeException {
    public RegenerationPremiumRequiredException(String reportId) {
        super("프리미엄이 필요한 기능입니다: " + reportId);
    }
}
