package kr.moondeuk.api.shared.analytics;

import static org.assertj.core.api.Assertions.assertThatCode;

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
}
