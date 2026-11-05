package kr.moondeuk.api.review.generation.queue.domain;

import java.time.Instant;

// 큐 경로의 파일 하나 청킹 커서·자투리·카운터(DEV-694, generation_chunking).
// 상태: PREPARING(슬라이싱 전) → TRANSCRIBING(창 전사 중) → CHUNKING(첫 창 소비 뒤) → CHUNKED(마지막 창 소비·청크 수 확정)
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

    // 창을 더 받는 중인가 — 청킹 워커가 잠근 뒤 이어서 처리할 수 있는 상태
    public boolean acceptsWindows() {
        return status == Status.TRANSCRIBING || status == Status.CHUNKING;
    }
}
