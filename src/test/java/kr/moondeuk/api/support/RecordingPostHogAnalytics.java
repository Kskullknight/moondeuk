package kr.moondeuk.api.support;

import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import kr.moondeuk.api.shared.analytics.PostHogProperties;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 브로드캐스트 푸시(DEV-619) 통합 테스트용 계측 기록기.
 *
 * <p>PostHog 클라이언트가 없으면 운영 구현은 조용히 no-op이라 발행 여부를 관찰할 수 없다 —
 * {@link ApiTestConfig}에 @Primary로 등록해 reminder_sent 호출을 기록한다.
 * 테스트 간 간섭은 memberId·kind 필터로 끊는다(전역 reset 불필요하나 제공은 한다).
 */
public class RecordingPostHogAnalytics extends PostHogAnalytics {

    public record ReminderSentEvent(String memberId, String deeplinkType, String kind) {
    }

    public record ReportReadySentEvent(String memberId, String folderId, String reportId, int cycleNo) {
    }

    // 생성 완료 푸시(DEV-634) — mode 는 GENERATE·REGENERATE 문자열
    public record GenerationReadySentEvent(String memberId, String folderId, String jobId, String mode) {
    }

    private final List<ReminderSentEvent> reminderSents = new CopyOnWriteArrayList<>();
    private final List<ReportReadySentEvent> reportReadySents = new CopyOnWriteArrayList<>();
    private final List<GenerationReadySentEvent> generationReadySents = new CopyOnWriteArrayList<>();

    public RecordingPostHogAnalytics() {
        super(Optional.empty(), new PostHogProperties(null, "https://us.i.posthog.com", "test"));
    }

    @Override
    public void reminderSent(String memberId, String deeplinkType, String kind) {
        reminderSents.add(new ReminderSentEvent(memberId, deeplinkType, kind));
        super.reminderSent(memberId, deeplinkType, kind); // 운영 경로(no-op) 보존
    }

    // 회독 완료 푸시(DEV-632) — reminder_sent(type=report)로 발행된다
    @Override
    public void reportReadySent(String memberId, String folderId, String reportId, int cycleNo) {
        reportReadySents.add(new ReportReadySentEvent(memberId, folderId, reportId, cycleNo));
        super.reportReadySent(memberId, folderId, reportId, cycleNo);
    }

    // 생성 완료 푸시(DEV-634) — GENERATE·REGENERATE 잡 성공 시 reminder_sent(type=folder)로 발행된다.
    // PostHogAnalytics.generationReadySent(memberId, folderId, jobId, mode) 는 구현이 추가해야 한다.
    @Override
    public void generationReadySent(String memberId, String folderId, String jobId, String mode) {
        generationReadySents.add(new GenerationReadySentEvent(memberId, folderId, jobId, mode));
        super.generationReadySent(memberId, folderId, jobId, mode);
    }

    // --- 테스트 관찰 ---

    public void reset() {
        reminderSents.clear();
        reportReadySents.clear();
        generationReadySents.clear();
    }

    public long generationReadySentCount(String memberId) {
        return generationReadySents.stream().filter(e -> e.memberId().equals(memberId)).count();
    }

    public GenerationReadySentEvent lastGenerationReadySent(String memberId) {
        return generationReadySents.stream()
                .filter(e -> e.memberId().equals(memberId))
                .reduce((first, second) -> second)
                .orElseThrow(() -> new AssertionError("생성 완료 푸시 계측 기록 없음: " + memberId));
    }

    public long reportReadySentCount(String memberId) {
        return reportReadySents.stream().filter(e -> e.memberId().equals(memberId)).count();
    }

    public ReportReadySentEvent lastReportReadySent(String memberId) {
        return reportReadySents.stream()
                .filter(e -> e.memberId().equals(memberId))
                .reduce((first, second) -> second)
                .orElseThrow(() -> new AssertionError("report 푸시 계측 기록 없음: " + memberId));
    }

    public long reminderSentCount(String memberId, String kind) {
        return reminderSents.stream()
                .filter(e -> e.memberId().equals(memberId) && e.kind().equals(kind))
                .count();
    }

    public ReminderSentEvent lastReminderSent(String memberId, String kind) {
        return reminderSents.stream()
                .filter(e -> e.memberId().equals(memberId) && e.kind().equals(kind))
                .reduce((first, second) -> second)
                .orElseThrow(() -> new AssertionError("reminder_sent 기록 없음: " + memberId));
    }
}
