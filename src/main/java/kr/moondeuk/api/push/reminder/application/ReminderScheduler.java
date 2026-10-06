package kr.moondeuk.api.push.reminder.application;

import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.push.reminder.domain.ReminderType;
import kr.moondeuk.api.push.reminder.repository.ReminderSegmentReader;
import kr.moondeuk.api.push.reminder.repository.ReminderSegmentReader.LapsedReviewer;
import kr.moondeuk.api.push.reminder.repository.ReminderStore;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * 리마인더 발사기 (DEV-592) — 발송 시각·일차는 app.push.reminder.* 설정으로 조정한다(기본 21:00 KST — 풀이 시간대 분포 피크 21-23시, D+1, 3·7일).
 *
 * - 케이스1(SIGNUP_NO_QUIZ): signup-after-days 전(KST) 가입했는데 퀴즈 폴더가 없는 멤버, 1회만.
 * - 케이스2(REVIEW_LAPSED_nD): 마지막 복습이 정확히 lapsed-days 전(KST)이고 지금 풀 카드가 있는 멤버.
 *   복습 재개 후 다시 이탈하면 재발송 — 마지막 복습보다 늦게 보낸 이력이 있으면 건너뛴다.
 * - 발송 이력을 먼저 남기고 쏜다 — 배치 중단 시 유실(1회 미발송)이 중복 발송보다 낫다.
 * - 유저별 실패 격리(PushDispatchScheduler 패턴).
 */
@Slf4j
@Component
public class ReminderScheduler {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final ReminderSegmentReader segmentReader;
    private final ReminderStore reminderStore;
    private final PushTokenStore tokenStore;
    private final List<ReminderSender> senders;
    private final PostHogAnalytics analytics;
    private final int signupAfterDays;
    private final List<Integer> lapsedDays;
    private final Clock clock;

    @Autowired
    public ReminderScheduler(ReminderSegmentReader segmentReader,
                             ReminderStore reminderStore,
                             PushTokenStore tokenStore,
                             List<ReminderSender> senders,
                             PostHogAnalytics analytics,
                             @Value("${app.push.reminder.signup-after-days:1}") int signupAfterDays,
                             @Value("${app.push.reminder.lapsed-days:3,7}") List<Integer> lapsedDays) {
        this(segmentReader, reminderStore, tokenStore, senders, analytics, signupAfterDays, lapsedDays, Clock.systemUTC());
    }

    ReminderScheduler(ReminderSegmentReader segmentReader,
                      ReminderStore reminderStore,
                      PushTokenStore tokenStore,
                      List<ReminderSender> senders,
                      PostHogAnalytics analytics,
                      int signupAfterDays,
                      List<Integer> lapsedDays,
                      Clock clock) {
        this.segmentReader = segmentReader;
        this.reminderStore = reminderStore;
        this.tokenStore = tokenStore;
        this.senders = senders;
        this.analytics = analytics;
        this.signupAfterDays = signupAfterDays;
        this.lapsedDays = lapsedDays;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.push.reminder.cron:0 0 21 * * *}", zone = "Asia/Seoul")
    public void dispatchReminders() {
        if (senders.stream().noneMatch(ReminderSender::ready)) {
            return; // dev 환경 — 키 미설정이면 조회조차 하지 않는다
        }
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, KST);
        dispatchSignupReminders(today, now);
        for (int daysAgo : lapsedDays) {
            dispatchLapsedReminders(today, daysAgo, now);
        }
    }

    private void dispatchSignupReminders(LocalDate today, Instant now) {
        Instant dayStart = today.minusDays(signupAfterDays).atStartOfDay(KST).toInstant();
        Instant dayEnd = today.minusDays(signupAfterDays - 1).atStartOfDay(KST).toInstant();
        ReminderType type = ReminderType.signupNoQuiz();
        for (String memberId : segmentReader.findSignupTargets(dayStart, dayEnd)) {
            dispatchTo(memberId, type, ReminderCopy.signupNoQuiz(type), now);
        }
    }

    private void dispatchLapsedReminders(LocalDate today, int daysAgo, Instant now) {
        Instant dayStart = today.minusDays(daysAgo).atStartOfDay(KST).toInstant();
        Instant dayEnd = today.minusDays(daysAgo - 1).atStartOfDay(KST).toInstant();
        ReminderType type = ReminderType.reviewLapsed(daysAgo);
        for (LapsedReviewer reviewer : segmentReader.findLapsedReviewers(dayStart, dayEnd, now)) {
            if (reviewer.dueCount() == 0) {
                continue; // 풀 카드가 없는데 "밀린 복습" 알림은 거짓말
            }
            boolean alreadySent = reminderStore.lastSentAt(reviewer.memberId(), type.kind())
                    .map(sentAt -> sentAt.isAfter(reviewer.lastReviewedAt()))
                    .orElse(false);
            if (alreadySent) {
                continue;
            }
            dispatchTo(reviewer.memberId(), type, ReminderCopy.reviewLapsed(type, reviewer.dueCount()), now);
        }
    }

    private void dispatchTo(String memberId, ReminderType type, ReminderMessage message, Instant now) {
        try {
            reminderStore.markSent(memberId, type.kind(), now);
            analytics.reminderSent(memberId, type.deeplinkType(), type.kind());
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
        } catch (Exception e) {
            log.error("리마인더 발송 실패: memberId={} kind={}", memberId, type.kind(), e);
        }
    }
}
