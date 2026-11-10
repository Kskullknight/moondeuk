package kr.moondeuk.api.review.generation.queue.application;

import java.util.Optional;

import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;

// 큐 워커가 LLM 을 부르기 전에 잡이 진행 중(RUNNING)이고 파일이 아직 끝나지 않았는지 본다(DEV-697·DEV-705). 잡 행이 없거나 이미 끝났거나
// 파일이 끝났으면(FAILED — 준비 영구 오류·청킹 거듭 실패·정체 포기 / FINALIZED) 만든 결과를 둘 곳이 없고 다시 해도 같으므로,
// 워커는 재전달 없이 그 단위를 끝낸다. 파일 가드가 없으면 실패한 파일의 창·청크·묶음이 LLM 을 계속 돌고 문항까지 공개돼,
// 잡 성공 시 그 파일이 removeSources + 환불되는데 문항은 남는다.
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

    // 잡에 이어 파일(청킹)도 본다 — 파일이 끝났으면(FAILED·FINALIZED) 그 파일의 단위는 더 처리하지 않는다
    static String stopReason(Optional<QuizGenerationJob> job, String jobId, Optional<GenerationChunking> chunking,
                             String fileId) {
        String stop = stopReason(job, jobId);
        if (stop != null) {
            return stop;
        }
        if (chunking.isEmpty()) {
            return "파일 청킹 행이 없음: " + fileId;
        }
        GenerationChunking.Status status = chunking.get().status();
        return status.terminal() ? "파일이 이미 끝남: " + fileId + " (" + status + ")" : null;
    }
}
