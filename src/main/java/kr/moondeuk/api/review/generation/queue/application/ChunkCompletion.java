package kr.moondeuk.api.review.generation.queue.application;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;

// 2단 카운터(DEV-694) — 호출자의 트랜잭션 안에서, 단위 종결(묶음 DONE·FAILED, 청크 SKIPPED·COMPLETED·FAILED)과 같은 트랜잭션으로 부른다
// (따로 커밋하면 그 사이 크래시로 "마지막" 판정이 영원히 오지 않는다). 묶음 종결 → 청크 완료 수 → 마지막 묶음이면 청크 종결 →
// 파일 완료 수 → 청킹이 끝났고(CHUNKED) 모든 청크가 끝났으면 ALL_CHUNKS_DONE. 그 전이의 승자만 true — 커밋 뒤 파일 마무리를 맡는다.
@Component
public class ChunkCompletion {

    private final GenerationChunkingRepository chunkings;
    private final GenerationChunkRepository chunks;

    public ChunkCompletion(GenerationChunkingRepository chunkings, GenerationChunkRepository chunks) {
        this.chunkings = chunkings;
        this.chunks = chunks;
    }

    // 청크 하나가 종결됐다 — 파일 완료 수를 올리고, 모든 청크가 끝났으면 true
    public boolean chunkFinished(String jobId, String fileId) {
        GenerationChunking chunking = chunkings.find(jobId, fileId)
                .orElseThrow(() -> new IllegalStateException("청킹 행이 없음: " + jobId + "/" + fileId));
        chunkings.chunkFinished(chunking.id());
        return chunkings.markAllChunksDone(chunking.id());
    }

    // 묶음 하나가 종결됐다 — 청크 완료 수를 올리고, 마지막 묶음이면 청크를 끝내고 파일 카운터로 넘긴다
    public boolean batchFinished(String chunkId, String jobId, String fileId, boolean failed) {
        chunks.batchFinished(chunkId, failed);
        if (!chunks.completeIfAllBatches(chunkId)) {
            return false;
        }
        return chunkFinished(jobId, fileId);
    }
}
