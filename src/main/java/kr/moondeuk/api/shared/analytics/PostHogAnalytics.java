package kr.moondeuk.api.shared.analytics;

import com.posthog.java.PostHog;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class PostHogAnalytics {

    private static final Logger log = LoggerFactory.getLogger(PostHogAnalytics.class);

    private final PostHog postHog;
    private final String environment;

    public PostHogAnalytics(Optional<PostHog> postHog, PostHogProperties properties) {
        this.postHog = postHog.orElse(null);
        this.environment = properties.environment();
    }

    public void quizGenerationCompleted(String memberId, int quizCount, double durationSeconds, String sourceType) {
        capture(memberId, "quiz_generation_completed", Map.of(
                "quiz_count", quizCount,
                "duration_seconds", durationSeconds,
                "source_type", sourceType));
    }

    public void quizGenerationFailed(String memberId, String reason) {
        capture(memberId, "quiz_generation_failed", Map.of("reason", reason));
    }

    public void notionImportCompleted(String memberId) {
        capture(memberId, "notion_import_completed", Map.of());
    }

    public void notionImportFailed(String memberId, String reason) {
        capture(memberId, "notion_import_failed", Map.of("reason", reason));
    }

    public void inviteRedeemed(String inviterMemberId, String inviteeMemberId) {
        capture(inviteeMemberId, "invite_redeemed", Map.of("inviter_member_id", inviterMemberId));
    }

    /** 리마인더 발송 (DEV-602) — CTR·발송 후 복귀율·대조군 분석의 분모. */
    public void reminderSent(String memberId, String deeplinkType, String kind) {
        capture(memberId, "reminder_sent", Map.of("type", deeplinkType, "kind", kind));
    }

    // 잠금화면 복습 due 푸시 발송 — 도달률·채점 전환의 분모. 리마인더 CTR 분모가 섞이지 않게 reminder_sent 와 분리한다.
    // kind: LA_START·LA_RESTART(iOS) | FCM(AOS). 푸시 제공자 수락 기준이며 기기 도달을 뜻하지 않는다.
    public void lockscreenPushSent(String memberId, String tokenKind) {
        capture(memberId, "lockscreen_push_sent", Map.of("kind", tokenKind));
    }

    // 회독 완료 푸시(DEV-632) — 리마인더 대시보드와 한 이벤트로 보도록 reminder_sent 에 싣는다.
    public void reportReadySent(String memberId, String folderId, String reportId, int cycleNo) {
        capture(memberId, "reminder_sent", Map.of(
                "type", "report",
                "kind", "FOLDER_REPORT",
                "folder_id", folderId,
                "report_id", reportId,
                "cycle_no", cycleNo));
    }

    // 생성·재생성 완료 푸시(DEV-634) — reminder_sent 에 type=folder 로 싣는다. mode: GENERATE | REGENERATE
    public void generationReadySent(String memberId, String folderId, String jobId, String mode) {
        capture(memberId, "reminder_sent", Map.of(
                "type", "folder",
                "kind", "GENERATION_READY",
                "folder_id", folderId,
                "job_id", jobId,
                "mode", mode));
    }

    // 구독 전환 정본 — RevenueCat 웹훅 기준이라 클라이언트 이벤트와 달리 유실이 없다.
    // 클라이언트의 paywall_viewed → purchase_started 퍼널은 이 이벤트로 닫는다.
    // store_environment(SANDBOX/PRODUCTION)로 TestFlight·테스트 결제를 분석에서 거른다.

    public void subscriptionStarted(String memberId, String productId, String store,
                                    String periodType, String storeEnvironment) {
        capture(memberId, "subscription_started",
                subscriptionProps(productId, store, periodType, storeEnvironment));
    }

    public void subscriptionRenewed(String memberId, String productId, String store,
                                    String periodType, String storeEnvironment) {
        capture(memberId, "subscription_renewed",
                subscriptionProps(productId, store, periodType, storeEnvironment));
    }

    /** reason = 웹훅 이벤트 타입(EXPIRATION·CANCELLATION 등), refund = 환불로 인한 즉시 만료 여부. */
    public void subscriptionExpired(String memberId, String productId, String reason, boolean refund) {
        Map<String, Object> props = new HashMap<>();
        putIfPresent(props, "product_id", productId);
        putIfPresent(props, "reason", reason);
        props.put("refund", refund);
        capture(memberId, "subscription_expired", props);
    }

    public void creditPackPurchased(String memberId, String productId, String store, String storeEnvironment) {
        capture(memberId, "credit_pack_purchased", subscriptionProps(productId, store, null, storeEnvironment));
    }

    // 웹훅 필드는 전부 nullable — Map.of는 null에 NPE라 수동으로 채운다.
    private static Map<String, Object> subscriptionProps(String productId, String store,
                                                         String periodType, String storeEnvironment) {
        Map<String, Object> props = new HashMap<>();
        putIfPresent(props, "product_id", productId);
        putIfPresent(props, "store", store);
        putIfPresent(props, "period_type", periodType);
        putIfPresent(props, "store_environment", storeEnvironment);
        return props;
    }

    private static void putIfPresent(Map<String, Object> props, String key, String value) {
        if (value != null) {
            props.put(key, value);
        }
    }

    private void capture(String memberId, String event, Map<String, Object> properties) {
        if (postHog == null) {
            return;
        }
        try {
            Map<String, Object> withEnv = new HashMap<>(properties);
            withEnv.put("environment", environment);
            postHog.capture(memberId, event, withEnv);
        } catch (RuntimeException e) {
            log.warn("PostHog capture 실패: {}", event, e);
        }
    }
}
