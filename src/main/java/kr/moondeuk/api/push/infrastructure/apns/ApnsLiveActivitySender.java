package kr.moondeuk.api.push.infrastructure.apns;

import kr.moondeuk.api.push.application.PushSendResult;
import kr.moondeuk.api.push.application.PushSender;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewReader;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * APNs push-to-start Live Activity 발송 (DEV-528, iOS 17.2+).
 *
 * 잠금화면 위젯을 서버가 직접 시작한다 — 페이로드에 attributes/content-state(첫 due 카드)를
 * 통째로 싣는다. FCM 중계는 이 푸시 타입을 지원하지 않아 APNs 직통이다.
 * 키(app.push.apns.key) 미설정이면 {@link #ready()} false — dev 환경에서 조용히 빠진다.
 */
@Slf4j
@Component
public class ApnsLiveActivitySender implements PushSender {

    private final TodayReviewReader todayReviewReader;
    private final ApnsLiveActivityClient client;

    @Autowired
    public ApnsLiveActivitySender(TodayReviewReader todayReviewReader, ApnsLiveActivityClient client) {
        this.todayReviewReader = todayReviewReader;
        this.client = client;
    }

    ApnsLiveActivitySender(TodayReviewReader todayReviewReader, ApnsLiveActivityClient.Transport transport) {
        this(todayReviewReader, new ApnsLiveActivityClient(transport));
    }

    @Override
    public boolean supports(PushTokenKind kind) {
        return kind == PushTokenKind.LA_START;
    }

    @Override
    public boolean ready() {
        return client.ready();
    }

    @Override
    public PushSendResult send(PushToken token) {
        List<TodayReviewRow> due = todayReviewReader.findDueBefore(token.memberId(), Instant.now());
        if (due.isEmpty()) {
            return PushSendResult.SKIPPED; // 발사기 재검증과 이 조회 사이에 채점됨 — 정상, 토큰 유지
        }
        return client.send(token.token(), ApnsLiveActivityPayload.startPayload(due.getFirst(), due.size()));
    }
}
