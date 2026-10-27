package kr.moondeuk.api.push.generation.application;

import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.reminder.application.ReminderFanout;
import kr.moondeuk.api.push.reminder.application.ReminderSender;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.push.reminder.repository.ReminderStore;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.review.generation.domain.QuizGenerationMode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationSucceededEvent;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 퀴즈 생성·재생성 완료 푸시 (DEV-634) — 잡이 SUCCEEDED 로 저장되면 폴더 주인에게 폴더 딥링크 알림을 보낸다.
 * {@link kr.moondeuk.api.push.report.application.ReportReadyNotifier} 와 같은 패턴(리마인더 센더 재사용).
 *
 * <ul>
 *   <li>한 잡에 최대 1회 — 중복 방지는 발행 쪽 책임(SUCCEEDED 저장 뒤 한 번만 사건을 낸다).</li>
 *   <li>@Async — APNs/FCM 왕복이 생성 잡 종료에 얹히지 않게 한다. 실패는 삼킨다(잡은 이미 커밋됨).</li>
 *   <li>수신거부(reminder_setting.enabled=false)면 보내지 않는다 — 리마인더와 같은 토글.</li>
 *   <li>토큰 단위 실패 격리 — 한 기기 실패가 다른 기기 발송을 막지 않는다.</li>
 * </ul>
 */
@Slf4j
@Component
public class GenerationReadyNotifier {

    static final String DEEPLINK_TYPE = "folder";
    private static final int FOLDER_NAME_MAX = 20;

    private final ReminderStore reminderStore;
    private final PushTokenStore tokenStore;
    private final List<ReminderSender> senders;
    private final PostHogAnalytics analytics;

    public GenerationReadyNotifier(ReminderStore reminderStore, PushTokenStore tokenStore,
                                   List<ReminderSender> senders, PostHogAnalytics analytics) {
        this.reminderStore = reminderStore;
        this.tokenStore = tokenStore;
        this.senders = senders;
        this.analytics = analytics;
    }

    // 기본 @Async 풀은 퀴즈 생성 잡과 공유돼 생성이 몰리면 푸시가 뒤로 밀린다 — 가상 스레드 실행기를 쓴다
    @Async("virtualTaskExecutor")
    @EventListener
    public void onGenerationSucceeded(QuizGenerationSucceededEvent event) {
        try {
            notifyOwner(event);
        } catch (Exception e) {
            log.error("생성 완료 푸시 실패: jobId={} folderId={}", event.jobId(), event.folderId(), e);
        }
    }

    private void notifyOwner(QuizGenerationSucceededEvent event) {
        if (senders.stream().noneMatch(ReminderSender::ready)) {
            return; // dev 환경 — 키 미설정
        }
        String memberId = event.memberId();
        if (!reminderStore.reminderEnabled(memberId)) {
            log.info("생성 완료 푸시 건너뜀(수신거부): jobId={} memberId={}", event.jobId(), memberId);
            return;
        }
        List<PushToken> tokens = tokenStore.findAllByMemberId(memberId);
        if (tokens.isEmpty()) {
            log.info("생성 완료 푸시 건너뜀(토큰 없음): jobId={} memberId={}", event.jobId(), memberId);
            return;
        }
        String folderName = ReminderFanout.shortenFolderName(event.folderName(), FOLDER_NAME_MAX);
        boolean regenerate = event.mode() == QuizGenerationMode.REGENERATE;
        ReminderMessage message = new ReminderMessage(
                regenerate ? "🎯 " + folderName + " 약점 맞춤 퀴즈 도착!" : "📝 " + folderName + " 퀴즈 준비 완료!",
                regenerate ? "틀렸던 개념 위주로 새로 만들었어요. 한 바퀴 더 돌아볼까요?" : "지금 바로 첫 문제를 풀어보세요",
                DEEPLINK_TYPE,
                Map.of("folderId", event.folderId(), "jobId", event.jobId()));
        analytics.generationReadySent(memberId, event.folderId(), event.jobId(), event.mode().name());
        ReminderFanout.sendToTokens(senders, tokenStore, tokens, message, "생성 완료 푸시");
        log.info("생성 완료 푸시 처리: jobId={} memberId={} mode={} tokens={}",
                event.jobId(), memberId, event.mode(), tokens.size());
    }
}
