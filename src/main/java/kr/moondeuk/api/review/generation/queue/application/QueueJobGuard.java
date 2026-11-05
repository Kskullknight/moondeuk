package kr.moondeuk.api.review.generation.queue.application;

import java.util.Optional;

import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;

// 큐 워커가 LLM 을 부르기 전에 잡이 진행 중(RUNNING)인지 본다(DEV-697). 잡 행이 없거나 이미 끝났으면 만든 결과를 둘 곳이 없고
// 다시 해도 같으므로, 워커는 재전달 없이 그 단위를 끝낸다.
// 큐 잡은 RUNNING 이 커밋된 뒤에만 메시지가 나가고(QueueJobLauncher), 모든 파일이 끝나야 RUNNING 을 벗어난다(JobCompletion).
final class QueueJobGuard {

    private QueueJobGuard() {
    }

    // 멈출 이유 — 진행 중이면 null
    static String stopReason(Optional<QuizGenerationJob> job, String jobId) {
        if (job.isEmpty()) {
            return "잡이 없음: " + jobId;
        }
        QuizGenerationStatus status = job.get().getStatus();
        return status == QuizGenerationStatus.RUNNING ? null : "잡이 진행 중이 아님: " + jobId + " (" + status + ")";
    }
}
