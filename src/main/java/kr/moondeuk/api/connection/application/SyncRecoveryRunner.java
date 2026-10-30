package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.billing.application.GenerationBillingService;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

// 서버가 비동기 작업 도중 죽으면 IN_PROGRESS·PENDING·RUNNING이 영원히 남으므로 기동 시 FAILED로 정리한다
@Slf4j
@Component
@RequiredArgsConstructor
public class SyncRecoveryRunner {

    private final NotionConnectionRepository connectionRepository;
    private final QuizGenerationJobRepository jobRepository;
    private final GenerationBillingService generationBillingService;
    private final QuizFolderRepository quizFolderRepository;

    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        int connections = connectionRepository.markAllSyncingAsFailed();
        if (connections > 0) {
            log.warn("IN_PROGRESS 잔류 커넥션 {}건을 FAILED로 정리했습니다.", connections);
        }

        // 크레딧 정산은 bulk-fail 전에 수행한다 — bulk UPDATE 후에는 어느 잡이 미완료였는지 알 수 없어 환불 불가.
        // 미완료 잡은 전부 실패 처리이므로 succeeded = 0(전량 환불). 정산 실패가 한 건 있어도 나머지 복구를 계속한다.
        List<QuizGenerationJob> unfinished = jobRepository.findAllUnfinished();
        for (QuizGenerationJob job : unfinished) {
            try {
                // 재기동으로 중단된 잡 — 성공 파일 없음, 선차감 크레딧 전량 환불
                generationBillingService.settle(job.getMemberId(), job.getId(), job.totalCredits());
            } catch (Exception e) {
                log.warn("잡 {} 크레딧 정산 실패 — 복구는 계속됩니다. (memberId={})",
                        job.getId(), job.getMemberId(), e);
            }
            if (job.isRegeneration() && job.getTargetFolderId() != null) {
                // 중단된 재생성 잡의 폴더 선점을 푼다(DEV-634) — 교체는 한 트랜잭션이라 폴더 자체는 손대지 않았다
                try {
                    quizFolderRepository.releaseRegeneration(job.getTargetFolderId(), job.getId());
                } catch (Exception e) {
                    log.warn("잡 {} 재생성 선점 해제 실패 — 복구는 계속됩니다. (folderId={})",
                            job.getId(), job.getTargetFolderId(), e);
                }
            }
        }

        int jobs = jobRepository.markAllUnfinishedAsFailed();
        if (jobs > 0) {
            log.warn("미완료 생성 잡 {}건을 FAILED로 정리했습니다.", jobs);
        }
    }
}
