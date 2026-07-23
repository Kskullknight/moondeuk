package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.domain.repository.NotionConnectionRepository;
import kr.moondeuk.api.review.repository.generation.QuizGenerationJobRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

// 서버가 비동기 작업 도중 죽으면 IN_PROGRESS·PENDING·RUNNING이 영원히 남으므로 기동 시 FAILED로 정리한다
@Slf4j
@Component
@RequiredArgsConstructor
public class SyncRecoveryRunner {

    private final NotionConnectionRepository connectionRepository;
    private final QuizGenerationJobRepository jobRepository;

    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        int connections = connectionRepository.markAllSyncingAsFailed();
        if (connections > 0) {
            log.warn("IN_PROGRESS 잔류 커넥션 {}건을 FAILED로 정리했습니다.", connections);
        }
        int jobs = jobRepository.markAllUnfinishedAsFailed();
        if (jobs > 0) {
            log.warn("미완료 생성 잡 {}건을 FAILED로 정리했습니다.", jobs);
        }
    }
}
