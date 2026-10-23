package kr.moondeuk.api.review.report.application;

import kr.moondeuk.api.billing.application.SubscriptionService;
import kr.moondeuk.api.review.report.domain.ReportAccess;
import kr.moondeuk.api.review.report.domain.ReportFreeTrialRepository;
import org.springframework.stereotype.Service;

// 리포트 열람 제한(DEV-671 후속) — 프리미엄은 전부 FULL, 무료는 사용자가 "무료로 1회 체험하기"로 고른 리포트만 FULL.
// 요금제는 조회할 때마다 판정한다(받을 당시 요금제를 기록하지 않음) — 해지하면 체험한 리포트 외엔 다시 잠긴다.
@Service
public class ReportAccessPolicy {

    private final SubscriptionService subscriptionService;
    private final ReportFreeTrialRepository freeTrialRepository;

    public ReportAccessPolicy(SubscriptionService subscriptionService, ReportFreeTrialRepository freeTrialRepository) {
        this.subscriptionService = subscriptionService;
        this.freeTrialRepository = freeTrialRepository;
    }

    /** @param trialAvailable TEASER 이고 무료 체험을 아직 안 썼다 — 앱이 "프리미엄으로 열기" 대신 체험 버튼을 보인다. */
    public record Decision(ReportAccess access, boolean trialAvailable) {
    }

    public Decision decide(String memberId, String reportId) {
        if (subscriptionService.isPremium(memberId)) {
            return new Decision(ReportAccess.FULL, false);
        }
        return freeTrialRepository.findReportId(memberId)
                .map(trialReportId -> trialReportId.equals(reportId)
                        ? new Decision(ReportAccess.FULL, false)
                        : new Decision(ReportAccess.TEASER, false))
                .orElse(new Decision(ReportAccess.TEASER, true));
    }

    public boolean isPremium(String memberId) {
        return subscriptionService.isPremium(memberId);
    }
}
