package kr.moondeuk.api.push.broadcast.application;

import kr.moondeuk.api.push.broadcast.api.dto.BroadcastPushResponse;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.reminder.application.ReminderSender;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.push.reminder.repository.ReminderSegmentReader;
import kr.moondeuk.api.push.reminder.repository.ReminderStore;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

/**
 * 관리자 브로드캐스트 푸시 (DEV-619) — 크레딧 개편·프리미엄 출시 고지. 리마인더 인프라 재사용.
 *
 * <p>불변식 (ReminderScheduler.dispatchTo 패턴 그대로):
 * <ul>
 *   <li>같은 회원·같은 kind 최대 1회 — reminder_log PK(member_id, kind)가 멱등 근거.
 *       재호출·중단 후 재호출에도 이력 있는 회원은 건너뛴다.</li>
 *   <li>발송 이력(markSent)을 실제 발송보다 먼저 남긴다 — 중단·실패 시
 *       유실(1회 미발송)이 중복 발송보다 낫다.</li>
 *   <li>회원 단위 실패 격리 — 한 회원의 발송 실패가 전체를 중단시키지 않는다.</li>
 *   <li>수신거부(reminder_setting.enabled=false)·탈퇴·토큰 없는 회원은 대상에서 선제외.</li>
 *   <li>dryRun 은 발송·이력·계측 전부 없이 대상 수만 센다.</li>
 * </ul>
 *
 * <p>의도적으로 서비스 레벨 트랜잭션을 두지 않는다 — markSent 가 회원마다 즉시 커밋되어야
 * 배치 중단 후 재호출 시 이미 발송된 회원이 보호된다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BroadcastPushService {

    private final ReminderSegmentReader segmentReader;
    private final ReminderStore reminderStore;
    private final PushTokenStore tokenStore;
    private final List<ReminderSender> senders;
    private final PostHogAnalytics analytics;

    public BroadcastPushResponse broadcast(BroadcastCommand command) {
        List<String> targets = segmentReader.findBroadcastTargets();
        if (command.dryRun()) {
            return BroadcastPushResponse.dryRun(targets.size());
        }
        if (senders.stream().noneMatch(ReminderSender::ready)) {
            // 센더가 하나도 준비 안 됐는데 markSent 부터 남기면 전원 유실 — 시작 전에 거절한다
            throw new IllegalStateException("준비된 푸시 센더가 없어 브로드캐스트를 시작할 수 없다");
        }
        ReminderMessage message = new ReminderMessage(command.title(), command.body(), command.deeplinkType());
        Instant now = Instant.now();
        int sent = 0;
        int skipped = 0;
        for (String memberId : targets) {
            if (reminderStore.lastSentAt(memberId, command.kind()).isPresent()) {
                skipped++; // 이미 발송 — 멱등
                continue;
            }
            if (dispatchTo(memberId, command, message, now)) {
                sent++;
            } else {
                skipped++;
            }
        }
        log.info("브로드캐스트 완료: kind={} target={} sent={} skipped={}",
                command.kind(), targets.size(), sent, skipped);
        return BroadcastPushResponse.of(targets.size(), sent, skipped);
    }

    /** markSent 선행 + 회원 단위 실패 격리 — ReminderScheduler.dispatchTo 와 동일 의미론. */
    private boolean dispatchTo(String memberId, BroadcastCommand command, ReminderMessage message, Instant now) {
        try {
            reminderStore.markSent(memberId, command.kind(), now);
            analytics.reminderSent(memberId, command.deeplinkType(), command.kind());
            for (PushToken token : tokenStore.findAllByMemberId(memberId)) {
                senders.stream()
                        .filter(s -> s.supports(token.kind()) && s.ready())
                        .forEach(sender -> {
                            boolean valid = sender.send(token, message);
                            if (!valid) {
                                tokenStore.deleteOwned(memberId, token.token());
                                log.info("무효 푸시 토큰 정리: memberId={} kind={}", memberId, token.kind());
                            }
                        });
            }
            return true;
        } catch (Exception e) {
            log.error("브로드캐스트 발송 실패: memberId={} kind={}", memberId, command.kind(), e);
            return false; // 이력은 이미 남았다 — 유실 > 중복
        }
    }
}
