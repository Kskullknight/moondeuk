package kr.moondeuk.api.push.restart.application;

import io.micrometer.core.instrument.MeterRegistry;
import kr.moondeuk.api.push.application.PushSendResult;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.infrastructure.apns.ApnsLiveActivityClient;
import kr.moondeuk.api.push.infrastructure.apns.ApnsLiveActivityPayload;
import kr.moondeuk.api.push.reminder.repository.ReminderSlotClaim;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.push.restart.repository.LockscreenRestartTargetReader;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewReader;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * iOS 잠금 카드 재시작 — Live Activity 는 시작 후 약 8시간이면 풀 수 없게 되고 2.0 앱은 스스로 다시 띄우지 못한다.
 * 슬롯마다 카드를 다시 시작하고, 깨어난 앱이 자기 큐 카드로 덮어쓴다.
 *
 * - 분산 락이 없어 슬롯마다 멤버별로 선점한다. 슬롯은 정시만 쓴다.
 * - 선점 뒤 발송이 실패해도 재시도하지 않는다. 다음 슬롯이 복구한다.
 * - 유저별 실패 격리(PushDispatchScheduler 패턴).
 */
@Slf4j
@Component
public class LockscreenRestartScheduler {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final String METRIC = "push.dispatch";
    private static final String LOG_KIND = "LOCKSCREEN_RESTART";
    private static final String TOKEN_KIND = PushTokenKind.LA_RESTART.name();

    private final LockscreenRestartTargetReader targetReader;
    private final TodayReviewReader todayReviewReader;
    private final LockscreenRestartCardPicker cardPicker;
    private final ReminderSlotClaim slotClaim;
    private final PushTokenStore tokenStore;
    private final ApnsLiveActivityClient client;
    private final MeterRegistry meterRegistry;
    private final PostHogAnalytics analytics;
    private final boolean enabled;
    private final int activeDays;
    private final Clock clock;

    @Autowired
    public LockscreenRestartScheduler(LockscreenRestartTargetReader targetReader,
                                      TodayReviewReader todayReviewReader,
                                      LockscreenRestartCardPicker cardPicker,
                                      ReminderSlotClaim slotClaim,
                                      PushTokenStore tokenStore,
                                      ApnsLiveActivityClient client,
                                      MeterRegistry meterRegistry,
                                      PostHogAnalytics analytics,
                                      @Value("${app.push.lockscreen-restart.enabled:false}") boolean enabled,
                                      @Value("${app.push.lockscreen-restart.active-days:14}") int activeDays) {
        this(targetReader, todayReviewReader, cardPicker, slotClaim, tokenStore, client, meterRegistry, analytics,
                enabled, activeDays, Clock.systemUTC());
    }

    LockscreenRestartScheduler(LockscreenRestartTargetReader targetReader,
                               TodayReviewReader todayReviewReader,
                               LockscreenRestartCardPicker cardPicker,
                               ReminderSlotClaim slotClaim,
                               PushTokenStore tokenStore,
                               ApnsLiveActivityClient client,
                               MeterRegistry meterRegistry,
                               PostHogAnalytics analytics,
                               boolean enabled,
                               int activeDays,
                               Clock clock) {
        this.targetReader = targetReader;
        this.todayReviewReader = todayReviewReader;
        this.cardPicker = cardPicker;
        this.slotClaim = slotClaim;
        this.tokenStore = tokenStore;
        this.client = client;
        this.meterRegistry = meterRegistry;
        this.analytics = analytics;
        this.enabled = enabled;
        this.activeDays = activeDays;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.push.lockscreen-restart.cron:0 0 7,15,23 * * *}", zone = "Asia/Seoul")
    public void dispatchSlot() {
        if (!enabled || !client.ready()) {
            return;
        }
        Instant now = clock.instant();
        Instant slotStart = now.atZone(KST).truncatedTo(ChronoUnit.HOURS).toInstant();
        for (String memberId : targetReader.findTargetMemberIds(now.minus(activeDays, ChronoUnit.DAYS))) {
            try {
                dispatchTo(memberId, slotStart, now);
            } catch (Exception e) {
                log.error("잠금 카드 재시작 푸시 실패: memberId={}", memberId, e);
            }
        }
    }

    private void dispatchTo(String memberId, Instant slotStart, Instant now) {
        Optional<TodayReviewRow> card = cardPicker.pick(todayReviewReader.findActive(memberId));
        Optional<String> folderId = card.flatMap(c -> targetReader.findFolderId(c.quizId()));
        if (folderId.isEmpty()) {
            count("no_card");
            return;
        }
        if (!slotClaim.claim(memberId, LOG_KIND, slotStart, now)) {
            return;
        }
        List<String> choices = new ArrayList<>(card.get().choices());
        Collections.shuffle(choices);
        Map<String, Object> payload = ApnsLiveActivityPayload.restartPayload(card.get(), folderId.get(), choices);
        tokenStore.findAllByMemberId(memberId).stream()
                .filter(token -> token.kind() == PushTokenKind.LA_RESTART)
                .forEach(token -> sendAndRecord(token, memberId, payload));
    }

    private void sendAndRecord(PushToken token, String memberId, Map<String, Object> payload) {
        PushSendResult result;
        try {
            result = client.send(token.token(), payload);
        } catch (RuntimeException e) {
            // 선점이 끝나 이 슬롯에 다시 보낼 기회가 없다 — 남은 기기까지 놓치지 않게 여기서 멈춘다
            count("failed");
            log.error("잠금 카드 재시작 푸시 실패: memberId={}", memberId, e);
            return;
        }
        switch (result) {
            case SENT -> {
                count("sent");
                analytics.lockscreenPushSent(memberId, TOKEN_KIND);
            }
            case SKIPPED -> count("skipped");
            case INVALID_TOKEN -> {
                count("invalid_token");
                tokenStore.deleteOwned(memberId, token.token());
                log.info("무효 푸시 토큰 정리: memberId={} kind={}", memberId, token.kind());
            }
        }
    }

    private void count(String result) {
        meterRegistry.counter(METRIC, "kind", TOKEN_KIND, "result", result).increment();
    }
}
