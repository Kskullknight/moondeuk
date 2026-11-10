package kr.moondeuk.api.review.generation.queue.domain;

import java.time.Instant;

// 큐 경로의 파일 하나 청킹 커서·자투리·카운터(DEV-694, generation_chunking).
// 상태: PREPARING(창을 자르는 중, 창 수 NULL — DEV-702 부터 자른 창은 바로 전사·청킹) → TRANSCRIBING(다 잘랐고 아직 소비 전)
//       → CHUNKING(창 소비 중) → CHUNKED(마지막 창 소비·청크 수 확정)
//       → ALL_CHUNKS_DONE(모든 청크 종결) → FINALIZING(파일 마무리 선점) → FINALIZED. 어느 단계든 FAILED 로 끝날 수 있다.
// nextWindow 는 청킹이 다음에 소비할 창, stateJson 은 증분 판정 상태(StreamingChunkingState), chunksTotal 은 CHUNKED 전엔 지금까지 만든 수.
public record GenerationChunking(
        String id,
        String jobId,
        String fileId,
        Status status,
        Integer windowsTotal,
        int windowsDone,
        int windowsFailed,
        int nextWindow,
        int sentencesTotal,
        int chunksTotal,
        int chunksDone,
        String stateJson,
        int chunkingAttempts,
        String failureCode,
        String errorMessage,
        Instant finalizedAt) {

    public enum Status {
        PREPARING, TRANSCRIBING, CHUNKING, CHUNKED, ALL_CHUNKS_DONE, FINALIZING, FINALIZED, FAILED;

        public boolean terminal() {
            return this == FINALIZED || this == FAILED;
        }
    }

    public static GenerationChunking preparing(String id, String jobId, String fileId) {
        return new GenerationChunking(id, jobId, fileId, Status.PREPARING, null, 0, 0, 0, 0, 0, 0, null, 0, null,
                null, null);
    }

    // 창을 더 받는 중인가 — 청킹 워커가 잠근 뒤 이어서 처리할 수 있는 상태. 자르는 중(PREPARING)에도 자른 창부터 받는다
    public boolean acceptsWindows() {
        return status == Status.PREPARING || status == Status.TRANSCRIBING || status == Status.CHUNKING;
    }

    // 창 수가 확정됐고 커서가 끝에 닿았다 — 처리할 창이 없어도 남은 구간을 내보내야 한다(다 소비한 뒤 자르기가 끝난 경우)
    public boolean allWindowsConsumed() {
        return windowsTotal != null && nextWindow >= windowsTotal;
    }
}
