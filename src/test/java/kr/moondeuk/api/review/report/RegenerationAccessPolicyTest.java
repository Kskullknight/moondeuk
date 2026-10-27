package kr.moondeuk.api.review.report;

import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository.RegenerationState;
import kr.moondeuk.api.review.report.application.RegenerationAccessPolicy;
import kr.moondeuk.api.review.report.application.ReportAccessPolicy;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.RegenerateStatus;
import kr.moondeuk.api.review.report.domain.ReportFreeTrialRepository;
import kr.moondeuk.api.review.report.exception.NoWeakConceptsException;
import kr.moondeuk.api.review.report.exception.RegenerationPremiumRequiredException;
import kr.moondeuk.api.review.report.exception.ReportAlreadyRegeneratedException;
import kr.moondeuk.api.review.report.exception.ReportNotLatestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RegenerationAccessPolicyTest {

    private static final Instant T0 = Instant.parse("2026-10-01T00:00:00Z");
    private static final Instant T1 = Instant.parse("2026-10-10T00:00:00Z");
    private static final Instant T2 = Instant.parse("2026-10-20T00:00:00Z");

    private final ReportAccessPolicy accessPolicy = mock(ReportAccessPolicy.class);
    private final ReportFreeTrialRepository freeTrial = mock(ReportFreeTrialRepository.class);
    private final RegenerationAccessPolicy policy = new RegenerationAccessPolicy(accessPolicy, freeTrial);

    private final FolderReport first = FolderReport.reconstitute("r1", "f1", 1, T0, T1, null);
    private final FolderReport second = FolderReport.reconstitute("r2", "f1", 2, T1, T2, null);
    private final List<FolderReport> history = List.of(first, second);
    private final RegenerationState fresh = new RegenerationState(null, null);

    @Test
    @DisplayName("최신 완료 리포트가 아니면 UNAVAILABLE")
    void notLatest_unavailable() {
        assertThat(policy.decide("m", first, history, fresh, true).status()).isEqualTo(RegenerateStatus.UNAVAILABLE);
    }

    @Test
    @DisplayName("진행 중 회독은 최신 판정에서 제외")
    void inProgressIgnored() {
        List<FolderReport> withOpen = List.of(first, second, FolderReport.start("f1", 3, T2));
        when(accessPolicy.isPremium("m")).thenReturn(true);
        assertThat(policy.decide("m", second, withOpen, fresh, true).status()).isEqualTo(RegenerateStatus.PREMIUM);
    }

    @Test
    @DisplayName("completedAt <= regeneratedAt 이면 UNAVAILABLE, 이후면 가능")
    void alreadyRegenerated_unavailable() {
        assertThat(policy.decide("m", second, history, new RegenerationState(T2, null), true).status())
                .isEqualTo(RegenerateStatus.UNAVAILABLE);
        when(accessPolicy.isPremium("m")).thenReturn(true);
        assertThat(policy.decide("m", second, history, new RegenerationState(T1, null), true).status())
                .isEqualTo(RegenerateStatus.PREMIUM);
    }

    @Test
    @DisplayName("약점 개념이 없으면 UNAVAILABLE")
    void noWeak_unavailable() {
        when(accessPolicy.isPremium("m")).thenReturn(true);
        assertThat(policy.decide("m", second, history, fresh, false).status()).isEqualTo(RegenerateStatus.UNAVAILABLE);
    }

    @Test
    @DisplayName("프리미엄 -> PREMIUM, activeJobId 동봉")
    void premium() {
        when(accessPolicy.isPremium("m")).thenReturn(true);
        var d = policy.decide("m", second, history, new RegenerationState(T1, "job1"), true);
        assertThat(d.status()).isEqualTo(RegenerateStatus.PREMIUM);
        assertThat(d.activeJobId()).isEqualTo("job1");
    }

    @Test
    @DisplayName("무료 + 체험 리포트 + 미소진 -> FREE_TRIAL")
    void freeTrial_available() {
        when(freeTrial.findReportId("m")).thenReturn(Optional.of("r2"));
        when(freeTrial.regenerationUsed("m")).thenReturn(false);
        assertThat(policy.decide("m", second, history, fresh, true).status()).isEqualTo(RegenerateStatus.FREE_TRIAL);
    }

    @Test
    @DisplayName("무료 + 체험 리포트 + 소진 -> LOCKED")
    void freeTrial_used_locked() {
        when(freeTrial.findReportId("m")).thenReturn(Optional.of("r2"));
        when(freeTrial.regenerationUsed("m")).thenReturn(true);
        assertThat(policy.decide("m", second, history, fresh, true).status()).isEqualTo(RegenerateStatus.LOCKED);
    }

    @Test
    @DisplayName("무료 + 다른 리포트로 체험 -> LOCKED, 체험 기록 없어도 LOCKED")
    void freeTrial_otherReport_locked() {
        when(freeTrial.findReportId("m")).thenReturn(Optional.of("r1"));
        assertThat(policy.decide("m", second, history, fresh, true).status()).isEqualTo(RegenerateStatus.LOCKED);
        when(freeTrial.findReportId("m")).thenReturn(Optional.empty());
        assertThat(policy.decide("m", second, history, new RegenerationState(null, "j"), true).activeJobId())
                .isEqualTo("j");
    }

    @Test
    @DisplayName("assertCanStart 예외 순서 - 최신 아님 -> 이미 재생성 -> 프리미엄 필요 -> 약점 없음")
    void assertCanStart_order() {
        // 최신 아님이 최우선(다른 조건도 모두 실패여도)
        assertThatThrownBy(() -> policy.assertCanStart("m", first, history, new RegenerationState(T2, null), false))
                .isInstanceOf(ReportNotLatestException.class);
        // 이미 재생성
        assertThatThrownBy(() -> policy.assertCanStart("m", second, history, new RegenerationState(T2, null), false))
                .isInstanceOf(ReportAlreadyRegeneratedException.class);
        // 무료이고 권한 없음 -> 약점 없음보다 먼저
        assertThatThrownBy(() -> policy.assertCanStart("m", second, history, fresh, false))
                .isInstanceOf(RegenerationPremiumRequiredException.class);
        // 프리미엄인데 약점 없음
        when(accessPolicy.isPremium("m")).thenReturn(true);
        assertThatThrownBy(() -> policy.assertCanStart("m", second, history, fresh, false))
                .isInstanceOf(NoWeakConceptsException.class);
        // 모두 통과
        policy.assertCanStart("m", second, history, fresh, true);
    }
}
