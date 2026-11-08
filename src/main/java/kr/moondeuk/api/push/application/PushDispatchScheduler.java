package kr.moondeuk.api.push.application;

import io.micrometer.core.instrument.MeterRegistry;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.repository.PushScheduleStore;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.review.reviewcard.repository.MemberDueReader;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * 발사기 (DEV-528) — 1분 주기로 due 가 지난 예약을 찾아 유저의 기기 토큰 전체에 발송한다.
 *
 * - 발사 직전 재검증: 그 사이 채점·삭제로 due 카드가 사라졌으면 쏘지 않고 예약만 갱신.
 * - 발송 후 다음 미래 due 로 재예약 — 앱이 안 열려도 연쇄 발사가 이어진다.
 * - 유저별 실패 격리(MemberPurgeScheduler 패턴) — 한 명 실패가 배치를 멈추지 않는다.
 * - 무효 토큰(만료·앱 삭제)은 발송자 판정에 따라 즉시 정리한다.
 */
@Slf4j
@Component
public class PushDispatchScheduler {

    // 성공 발송이 로그·DB 어디에도 안 남아 도달률을 잴 수 없었다 — 발송 결과를 토큰 단위로 센다.
    static final String METRIC = "push.dispatch";

    private final PushScheduleStore scheduleStore;
    private final PushTokenStore tokenStore;
    private final MemberDueReader dueReader;
    private final PushRescheduler rescheduler;
    private final List<PushSender> senders;
    private final MeterRegistry meterRegistry;
    private final PostHogAnalytics analytics;

    public PushDispatchScheduler(PushScheduleStore scheduleStore,
                                 PushTokenStore tokenStore,
                                 MemberDueReader dueReader,
                                 PushRescheduler rescheduler,
                                 List<PushSender> senders,
                                 MeterRegistry meterRegistry,
                                 PostHogAnalytics analytics) {
        this.scheduleStore = scheduleStore;
        this.tokenStore = tokenStore;
        this.dueReader = dueReader;
        this.rescheduler = rescheduler;
        this.senders = senders;
        this.meterRegistry = meterRegistry;
        this.analytics = analytics;
    }

    @Scheduled(fixedDelay = 60_000)
    public void dispatchDue() {
        Instant now = Instant.now();
        List<String> memberIds = scheduleStore.findDueMemberIds(now);
        for (String memberId : memberIds) {
            try {
                dispatchFor(memberId, now);
            } catch (Exception e) {
                log.error("복습 due 푸시 발사 실패: memberId={}", memberId, e);
                rescheduler.reschedule(memberId); // 예약이 과거에 머물러 매분 재실패하지 않도록
            }
        }
    }

    private void dispatchFor(String memberId, Instant now) {
        if (!dueReader.hasDueAt(memberId, now)) {
            count("none", "no_due");
            rescheduler.reschedule(memberId); // 그 사이 채점·삭제됨 — 빈 푸시 방지
            return;
        }
        for (PushToken token : tokenStore.findAllByMemberId(memberId)) {
            senders.stream()
                    .filter(s -> s.supports(token.kind()) && s.ready())
                    .forEach(sender -> sendAndRecord(sender, token, memberId));
        }
        rescheduler.reschedule(memberId);
    }

    private void sendAndRecord(PushSender sender, PushToken token, String memberId) {
        String kind = token.kind().name();
        PushSendResult result;
        try {
            result = sender.send(token);
        } catch (RuntimeException e) {
            count(kind, "failed");
            throw e;
        }
        switch (result) {
            case SENT -> {
                count(kind, "sent");
                analytics.lockscreenPushSent(memberId, kind);
            }
            case SKIPPED -> count(kind, "skipped");
            case INVALID_TOKEN -> {
                count(kind, "invalid_token");
                tokenStore.deleteOwned(memberId, token.token());
                log.info("무효 푸시 토큰 정리: memberId={} kind={}", memberId, token.kind());
            }
        }
    }

    private void count(String kind, String result) {
        meterRegistry.counter(METRIC, "kind", kind, "result", result).increment();
    }
}
