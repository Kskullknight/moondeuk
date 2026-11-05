package kr.moondeuk.api.shared.logging;

import io.sentry.Hint;
import io.sentry.SentryEvent;
import io.sentry.protocol.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sentry 이벤트에 "누구·어디서"를 붙이는 프로세서.
 * 별도 배선 없이 MDC(요청 필터·Brave·워크벤치·잡이 이미 채우고, 비동기 스레드로 전파되는 값)를 읽는다.
 * 프로세서는 captureEvent를 호출한 스레드에서 동기로 돌기 때문에 그 스레드의 MDC가 곧 이벤트의 컨텍스트다.
 */
class SentryMdcContextProcessorTest {

    private final SentryMdcContextProcessor processor = new SentryMdcContextProcessor();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Nested
    class 유저 {

        @Test
        void MDC의_userId를_user_id로_붙인다() {
            // given
            MDC.put("userId", "member-42");
            SentryEvent event = new SentryEvent();

            // when
            SentryEvent result = processor.process(event, new Hint());

            // then
            assertThat(result.getUser()).isNotNull();
            assertThat(result.getUser().getId()).isEqualTo("member-42");
        }

        @Test
        void 이미_user가_있으면_다른_필드는_보존하고_비어_있는_id만_채운다() {
            // given — SentryUserFilter(요청 스레드)가 먼저 username을 채운 경우
            MDC.put("userId", "member-42");
            SentryEvent event = new SentryEvent();
            User existing = new User();
            existing.setUsername("member-42@login");
            event.setUser(existing);

            // when
            SentryEvent result = processor.process(event, new Hint());

            // then
            assertThat(result.getUser().getId()).isEqualTo("member-42");
            assertThat(result.getUser().getUsername()).isEqualTo("member-42@login");
        }

        @Test
        void 이미_user_id가_있으면_덮어쓰지_않는다() {
            // given
            MDC.put("userId", "member-42");
            SentryEvent event = new SentryEvent();
            User existing = new User();
            existing.setId("explicit-id");
            event.setUser(existing);

            // when
            SentryEvent result = processor.process(event, new Hint());

            // then
            assertThat(result.getUser().getId()).isEqualTo("explicit-id");
        }
    }

    @Nested
    class 태그 {

        @Test
        void traceId와_잡_워크벤치_키를_같은_이름의_태그로_붙인다() {
            // given
            MDC.put("traceId", "6a7197d8012f21fc98b863feec2f1266");
            MDC.put("jobId", "job-7");
            MDC.put("workbench_run_id", "run-3");
            MDC.put("workbench_pipeline", "semantic");
            SentryEvent event = new SentryEvent();

            // when
            SentryEvent result = processor.process(event, new Hint());

            // then
            assertThat(result.getTag("traceId")).isEqualTo("6a7197d8012f21fc98b863feec2f1266");
            assertThat(result.getTag("jobId")).isEqualTo("job-7");
            assertThat(result.getTag("workbench_run_id")).isEqualTo("run-3");
            assertThat(result.getTag("workbench_pipeline")).isEqualTo("semantic");
        }

        @Test
        void 큐_워커의_큐_이름_메시지_파일_단위_키를_같은_이름의_태그로_붙인다() {
            // given — 생성 파이프라인 큐 워커(DEV-694)가 메시지 처리 중 심는 키
            MDC.put("queue", "concept");
            MDC.put("messageId", "m-1");
            MDC.put("fileId", "file-3");
            MDC.put("unitId", "chunk-9");
            SentryEvent event = new SentryEvent();

            // when
            SentryEvent result = processor.process(event, new Hint());

            // then
            assertThat(result.getTag("queue")).isEqualTo("concept");
            assertThat(result.getTag("messageId")).isEqualTo("m-1");
            assertThat(result.getTag("fileId")).isEqualTo("file-3");
            assertThat(result.getTag("unitId")).isEqualTo("chunk-9");
        }

        @Test
        void 허용_목록_밖의_MDC_키는_태그로_복사하지_않는다() {
            // given — spanId 등은 MDC 컨텍스트 블록으로 이미 들어가므로 태그(검색용)로는 안 올린다
            MDC.put("spanId", "f75211344cf350fe");
            SentryEvent event = new SentryEvent();

            // when
            SentryEvent result = processor.process(event, new Hint());

            // then
            assertThat(result.getTag("spanId")).isNull();
        }

        @Test
        void 이미_있는_태그는_덮어쓰지_않는다() {
            // given
            MDC.put("traceId", "from-mdc");
            SentryEvent event = new SentryEvent();
            event.setTag("traceId", "explicit");

            // when
            SentryEvent result = processor.process(event, new Hint());

            // then
            assertThat(result.getTag("traceId")).isEqualTo("explicit");
        }
    }

    @Nested
    class MDC가_비어_있으면 {

        @Test
        void 이벤트를_그대로_둔다() {
            // given
            SentryEvent event = new SentryEvent();

            // when
            SentryEvent result = processor.process(event, new Hint());

            // then
            assertThat(result.getUser()).isNull();
            assertThat(result.getTags()).isNullOrEmpty();
        }
    }
}
