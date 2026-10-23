package kr.moondeuk.api.review.report.application;

import kr.moondeuk.api.billing.application.SubscriptionService;
import kr.moondeuk.api.review.report.domain.ReportAccess;
import kr.moondeuk.api.review.report.repository.FolderReportQueryReader;
import org.springframework.stereotype.Service;

// 리포트 열람 제한(DEV-671) — 프리미엄은 전부 FULL, 무료는 계정에서 가장 먼저 완주한 리포트만 FULL.
// 요금제는 조회할 때마다 판정한다(받을 당시 요금제를 기록하지 않음) — 해지하면 첫 리포트 외엔 다시 잠긴다.
@Service
public class ReportAccessPolicy {

    private final SubscriptionService subscriptionService;
    private final FolderReportQueryReader reader;

    public ReportAccessPolicy(SubscriptionService subscriptionService, FolderReportQueryReader reader) {
        this.subscriptionService = subscriptionService;
        this.reader = reader;
    }

    public ReportAccess decide(String memberId, String reportId) {
        if (subscriptionService.isPremium(memberId)) {
            return ReportAccess.FULL;
        }
        boolean first = reader.firstCompletedReportId(memberId).map(reportId::equals).orElse(false);
        return first ? ReportAccess.FULL : ReportAccess.TEASER;
    }
}
