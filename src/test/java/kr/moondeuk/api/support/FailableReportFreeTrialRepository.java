package kr.moondeuk.api.support;

import kr.moondeuk.api.review.report.domain.ReportFreeTrialRepository;
import kr.moondeuk.api.review.report.repository.ReportFreeTrialRepositoryImpl;

import java.time.Instant;
import java.util.Optional;

/**
 * 운영 무료 체험 저장소를 그대로 위임하되, {@link #failNextMarkRegenerated} 가 켜져 있으면 재생성 기록을 쓴 직후 한 번 던진다(DEV-634) —
 * 교체 트랜잭션이 마지막 단계에서 실패해도 전부 되돌아가는지 확인하는 용도. 기본은 꺼져 있어 다른 테스트에 영향이 없다.
 */
public class FailableReportFreeTrialRepository implements ReportFreeTrialRepository {

    private final ReportFreeTrialRepositoryImpl delegate;
    public volatile boolean failNextMarkRegenerated;

    public FailableReportFreeTrialRepository(ReportFreeTrialRepositoryImpl delegate) {
        this.delegate = delegate;
    }

    @Override
    public Optional<String> findReportId(String memberId) {
        return delegate.findReportId(memberId);
    }

    @Override
    public boolean claim(String memberId, String reportId, Instant now) {
        return delegate.claim(memberId, reportId, now);
    }

    @Override
    public boolean regenerationUsed(String memberId) {
        return delegate.regenerationUsed(memberId);
    }

    @Override
    public void markRegenerated(String memberId, Instant now) {
        delegate.markRegenerated(memberId, now);
        if (failNextMarkRegenerated) {
            failNextMarkRegenerated = false;
            throw new IllegalStateException("교체 트랜잭션 실패(테스트 주입)");
        }
    }

    @Override
    public void deleteByMemberId(String memberId) {
        delegate.deleteByMemberId(memberId);
    }
}
