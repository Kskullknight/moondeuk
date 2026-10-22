package kr.moondeuk.api.push.report.application;

import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.reminder.application.ReminderSender;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.push.reminder.repository.ReminderStore;
import kr.moondeuk.api.push.report.repository.ReportPushTargetReader;
import kr.moondeuk.api.push.report.repository.ReportPushTargetReader.ReportPushTarget;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.review.report.domain.FolderReportCompletedEvent;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 회독 완료 푸시 (DEV-632) — 리포트가 열리면 폴더 주인에게 리포트 딥링크 알림을 보낸다. 리마인더 센더 재사용.
 *
 * <ul>
 *   <li>한 리포트에 최대 1회 — 중복 방지는 발행 쪽 책임(완료 전이에 성공한 호출만 사건을 낸다).
 *       reminder_log 는 kind 가 varchar(20)라 리포트별 키를 담지 못해 쓰지 않는다.</li>
 *   <li>@Async — APNs/FCM 왕복이 채점 204 응답에 얹히지 않게 한다. 실패는 삼킨다(채점·완료는 이미 커밋됨).</li>
 *   <li>수신거부(reminder_setting.enabled=false)면 보내지 않는다 — 리마인더와 같은 토글.</li>
 *   <li>토큰 단위 실패 격리 — 한 기기 실패가 다른 기기 발송을 막지 않는다.</li>
 *   <li>건너뜀·발송 결과를 info 로 남긴다 — 실기기에서 "안 왔다"가 서버 미발송인지 기기 미표시인지 로그로 가른다.</li>
 * </ul>
 */
@Slf4j
@Component
public class ReportReadyNotifier {

    static final String DEEPLINK_TYPE = "report";
    private static final int FOLDER_NAME_MAX = 20;

    private final ReportPushTargetReader targetReader;
    private final ReminderStore reminderStore;
    private final PushTokenStore tokenStore;
    private final List<ReminderSender> senders;
    private final PostHogAnalytics analytics;

    public ReportReadyNotifier(ReportPushTargetReader targetReader, ReminderStore reminderStore,
                               PushTokenStore tokenStore, List<ReminderSender> senders, PostHogAnalytics analytics) {
        this.targetReader = targetReader;
        this.reminderStore = reminderStore;
        this.tokenStore = tokenStore;
        this.senders = senders;
        this.analytics = analytics;
    }

    // 기본 @Async 풀(코어 8)은 퀴즈 생성 잡과 공유돼 생성이 몰리면 푸시가 뒤로 밀린다 — 가상 스레드 실행기를 쓴다
    @Async("virtualTaskExecutor")
    @EventListener
    public void onReportCompleted(FolderReportCompletedEvent event) {
        try {
            notifyOwner(event);
        } catch (Exception e) {
            log.error("리포트 완료 푸시 실패: reportId={} folderId={}", event.reportId(), event.folderId(), e);
        }
    }

    private void notifyOwner(FolderReportCompletedEvent event) {
        if (senders.stream().noneMatch(ReminderSender::ready)) {
            return; // dev 환경 — 키 미설정
        }
        Optional<ReportPushTarget> found = targetReader.findByFolderId(event.folderId());
        if (found.isEmpty()) {
            log.info("리포트 완료 푸시 건너뜀(폴더 없음): reportId={} folderId={}", event.reportId(), event.folderId());
            return; // 그사이 폴더가 지워졌다
        }
        ReportPushTarget target = found.get();
        if (!reminderStore.reminderEnabled(target.memberId())) {
            log.info("리포트 완료 푸시 건너뜀(수신거부): reportId={} memberId={}", event.reportId(), target.memberId());
            return;
        }
        List<PushToken> tokens = tokenStore.findAllByMemberId(target.memberId());
        if (tokens.isEmpty()) {
            log.info("리포트 완료 푸시 건너뜀(토큰 없음): reportId={} memberId={}", event.reportId(), target.memberId());
            return;
        }
        ReminderMessage message = new ReminderMessage(
                "📬 " + shorten(target.folderName()) + " " + event.cycleNo() + "회독 완주!",
                "이번 회독 리포트가 도착했어요. 지금 열어보세요",
                DEEPLINK_TYPE,
                Map.of("folderId", event.folderId(), "reportId", event.reportId()));
        analytics.reportReadySent(target.memberId(), event.folderId(), event.reportId(), event.cycleNo());
        for (PushToken token : tokens) {
            sendTo(token, message);
        }
        log.info("리포트 완료 푸시 처리: reportId={} memberId={} cycleNo={} tokens={}",
                event.reportId(), target.memberId(), event.cycleNo(), tokens.size());
    }

    private void sendTo(PushToken token, ReminderMessage message) {
        for (ReminderSender sender : senders) {
            if (!sender.supports(token.kind()) || !sender.ready()) {
                continue;
            }
            try {
                if (sender.send(token, message)) {
                    log.info("리포트 완료 푸시 발송: memberId={} kind={}", token.memberId(), token.kind());
                } else {
                    tokenStore.deleteOwned(token.memberId(), token.token());
                    log.info("무효 푸시 토큰 정리: memberId={} kind={}", token.memberId(), token.kind());
                }
            } catch (Exception e) {
                log.error("리포트 완료 푸시 토큰 발송 실패: memberId={} kind={}", token.memberId(), token.kind(), e);
            }
        }
    }

    private static String shorten(String folderName) {
        return folderName.length() <= FOLDER_NAME_MAX ? folderName : folderName.substring(0, FOLDER_NAME_MAX) + "…";
    }
}
