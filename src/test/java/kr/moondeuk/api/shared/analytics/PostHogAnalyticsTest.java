package kr.moondeuk.api.shared.analytics;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.posthog.java.PostHog;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PostHogAnalyticsTest {

    private PostHogProperties props() {
        return new PostHogProperties(null, "https://us.i.posthog.com", "test");
    }

    @Test
    void doesNothingWhenClientAbsent() {
        PostHogAnalytics analytics = new PostHogAnalytics(Optional.empty(), props());
        assertThatCode(() -> {
            analytics.quizGenerationCompleted("m1", 5, 1.2, "notion");
            analytics.quizGenerationFailed("m1", "empty_content");
            analytics.notionImportCompleted("m1");
            analytics.notionImportFailed("m1", "connection_revoked");
        }).doesNotThrowAnyException();
    }

    @Test
    void lockscreenPushSent는_토큰_kind와_환경을_싣는다() {
        PostHog postHog = mock(PostHog.class);

        new PostHogAnalytics(Optional.of(postHog), props()).lockscreenPushSent("m1", "LA_START");

        verify(postHog).capture("m1", "lockscreen_push_sent",
                Map.of("kind", "LA_START", "environment", "test"));
    }
}
