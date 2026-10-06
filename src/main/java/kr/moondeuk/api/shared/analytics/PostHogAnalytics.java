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
