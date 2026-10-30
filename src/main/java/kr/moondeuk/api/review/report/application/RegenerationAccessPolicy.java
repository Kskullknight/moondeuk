package kr.moondeuk.api.review.report.application;

import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository.RegenerationState;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.RegenerateStatus;
import kr.moondeuk.api.review.report.domain.ReportFreeTrialRepository;
import kr.moondeuk.api.review.report.exception.NoWeakConceptsException;
import kr.moondeuk.api.review.report.exception.RegenerationPremiumRequiredException;
import kr.moondeuk.api.review.report.exception.ReportAlreadyRegeneratedException;
import kr.moondeuk.api.review.report.exception.ReportNotLatestException;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;

// 약점 재생성 권한 판정(DEV-634) — 상세 응답의 regenerate 값과 시작 API 의 검증이 같은 규칙을 쓴다.
@Service
public class RegenerationAccessPolicy {

    private final ReportAccessPolicy accessPolicy;
    private final ReportFreeTrialRepository freeTrialRepository;

    public RegenerationAccessPolicy(ReportAccessPolicy accessPolicy, ReportFreeTrialRepository freeTrialRepository) {
        this.accessPolicy = accessPolicy;
        this.freeTrialRepository = freeTrialRepository;
    }

    /** @param activeJobId 진행 중인 재생성 잡(없으면 null) — 상태와 무관하게 항상 채운다. */
    public record Decision(RegenerateStatus status, String activeJobId) {
    }

    public Decision decide(String memberId, FolderReport report, List<FolderReport> history,
                           RegenerationState state, boolean hasWeakConcept) {
        String activeJobId = state.activeJobId();
        if (!isLatestCompleted(report, history) || alreadyRegenerated(report, state) || !hasWeakConcept) {
            return new Decision(RegenerateStatus.UNAVAILABLE, activeJobId);
        }
        if (accessPolicy.isPremium(memberId)) {
            return new Decision(RegenerateStatus.PREMIUM, activeJobId);
        }
        if (freeTrialAvailable(memberId, report)) {
            return new Decision(RegenerateStatus.FREE_TRIAL, activeJobId);
        }
        return new Decision(RegenerateStatus.LOCKED, activeJobId);
    }

    /** 완료된 리포트 중 cycleNo 가 가장 큰 것이 이 리포트인가. */
    public static boolean isLatestCompleted(FolderReport report, List<FolderReport> history) {
        return history.stream()
                .filter(past -> !past.isInProgress())
                .max(Comparator.comparingInt(FolderReport::getCycleNo))
                .map(latest -> latest.getId().equals(report.getId()))
                .orElse(false);
    }

    /** 이 리포트가 끝난 뒤 이미 재생성했는가 — 재생성 시각이 리포트 완료 시각 이후(같은 시각 포함). */
    public static boolean alreadyRegenerated(FolderReport report, RegenerationState state) {
        return state.regeneratedAt() != null && !report.getCompletedAt().isAfter(state.regeneratedAt());
    }

    /** 시작 검증 — §4.7 순서대로 던진다: 최신 아님 → 이미 재생성 → 권한 없음 → 약점 없음. */
    public void assertCanStart(String memberId, FolderReport report, List<FolderReport> history,
                               RegenerationState state, boolean hasWeakConcept) {
        if (!isLatestCompleted(report, history)) {
            throw new ReportNotLatestException(report.getId());
        }
        if (alreadyRegenerated(report, state)) {
            throw new ReportAlreadyRegeneratedException(report.getId());
        }
        if (!accessPolicy.isPremium(memberId) && !freeTrialAvailable(memberId, report)) {
            throw new RegenerationPremiumRequiredException(report.getId());
        }
        if (!hasWeakConcept) {
            throw new NoWeakConceptsException(report.getId());
        }
    }

    private boolean freeTrialAvailable(String memberId, FolderReport report) {
        return freeTrialRepository.findReportId(memberId).filter(report.getId()::equals).isPresent()
                && !freeTrialRepository.regenerationUsed(memberId);
    }
}
