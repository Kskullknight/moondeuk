package kr.moondeuk.api.push.reminder.repository;

import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.support.AbstractConcurrencyIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** 인스턴스가 여러 대여도 슬롯마다 멤버당 한 번만 발송하도록 하는 원자적 선점. */
class ReminderSlotClaimIntegrationTest extends AbstractConcurrencyIntegrationTest {

    static final String KIND = "LOCKSCREEN_RESTART";
    static final Instant SLOT = Instant.parse("2026-11-06T06:00:00Z");
    static final Instant NEXT_SLOT = Instant.parse("2026-11-06T14:00:00Z");

    @Autowired
    ReminderSlotClaim claim;

    @Autowired
    PushTokenStore tokenStore;

    @Test
    void 첫_선점은_성공한다() {
        assertThat(claim.claim(member(), KIND, SLOT, SLOT.plusMillis(5))).isTrue();
    }

    @Test
    void 같은_슬롯_두번째_선점은_실패한다() {
        String memberId = member();
        claim.claim(memberId, KIND, SLOT, SLOT.plusMillis(5));

        assertThat(claim.claim(memberId, KIND, SLOT, SLOT.plusMillis(9))).isFalse();
    }

    @Test
    void 다음_슬롯_선점은_성공한다() {
        String memberId = member();
        claim.claim(memberId, KIND, SLOT, SLOT.plusMillis(5));

        assertThat(claim.claim(memberId, KIND, NEXT_SLOT, NEXT_SLOT.plusMillis(5))).isTrue();
    }

    @Test
    void 동시_선점은_하나만_성공한다() throws Exception {
        String memberId = member();
        AtomicInteger won = new AtomicInteger();

        List<Throwable> failures = runConcurrently(2, () -> {
            if (claim.claim(memberId, KIND, SLOT, SLOT.plusMillis(5))) {
                won.incrementAndGet();
            }
        });

        assertThat(failures).isEmpty();
        assertThat(won).hasValue(1);
    }

    @Test
    void LA_RESTART_토큰은_upsert_후_조회된다() {
        String memberId = member();
        tokenStore.upsert(new PushToken("tok-" + memberId, memberId, PushPlatform.IOS, PushTokenKind.LA_RESTART));

        assertThat(tokenStore.findAllByMemberId(memberId))
                .extracting(PushToken::kind)
                .containsExactly(PushTokenKind.LA_RESTART);
    }

    private String member() {
        return UUID.randomUUID().toString();
    }
}
