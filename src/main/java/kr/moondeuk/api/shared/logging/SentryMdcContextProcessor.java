package kr.moondeuk.api.shared.logging;

import io.sentry.EventProcessor;
import io.sentry.Hint;
import io.sentry.SentryEvent;
import io.sentry.protocol.User;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Sentry 이벤트에 "누구·어디서"를 MDC에서 읽어 붙인다.
 * <p>
 * MDC는 요청 필터(userId)·Brave(traceId)·잡/워크벤치(jobId, workbench_*)가 이미 채우고,
 * {@code mdcTaskDecorator}가 비동기 스레드로 전파한다. Sentry의 {@code SentryUserProvider}는 HTTP 요청
 * 스레드에서만 동작해 비동기 잡 실패(우리 장애의 대부분)에는 유저가 붙지 않으므로, 대신 이 프로세서가
 * captureEvent를 호출한 스레드의 MDC를 읽는다 — 요청·비동기·log.error·명시 captureException 경로 모두 한 코드로 커버.
 * <p>
 * user.id는 JWT subject(불투명한 member id)라 send-default-pii=false인 prod에서도 안전하다.
 * 태그는 검색·알림용 소수만 허용 목록으로 올린다(MDC 전체는 이미 "MDC" 컨텍스트 블록으로 들어간다).
 * 이미 채워진 user.id·태그는 덮어쓰지 않는다.
 */
@Component
public class SentryMdcContextProcessor implements EventProcessor {

    static final String USER_ID_KEY = "userId";
    static final List<String> TAG_KEYS = List.of("traceId", "jobId", "workbench_run_id", "workbench_pipeline",
            "queue", "messageId", "fileId", "unitId");

    @Override
    public SentryEvent process(SentryEvent event, Hint hint) {
        attachUser(event);
        attachTags(event);
        return event;
    }

    private void attachUser(SentryEvent event) {
        String userId = MDC.get(USER_ID_KEY);
        if (userId == null) {
            return;
        }
        User user = event.getUser() != null ? event.getUser() : new User();
        if (user.getId() == null) {
            user.setId(userId);
        }
        event.setUser(user);
    }

    private void attachTags(SentryEvent event) {
        for (String key : TAG_KEYS) {
            String value = MDC.get(key);
            if (value != null && event.getTag(key) == null) {
                event.setTag(key, value);
            }
        }
    }
}
