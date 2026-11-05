package kr.moondeuk.api.review.generation.queue.application;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobProgressRepository;
import lombok.extern.slf4j.Slf4j;

// 큐 경로 진행률(DEV-694) — 기존 단계 진행률(StagedProgress, DEV-655)과 같은 구간을 메모리 대신 DB 카운터로 계산한다.
//   파일: 준비 0 · 창 전사 5 + 40 × 끝난 창 / 창 수 · 청킹 끝(CHUNKED) 50 + 50 × 청크 단계 / (3 × 청크 수) · 모든 청크 끝·마무리·종결 100.
//   청크 단계: 끝난 청크 3, 개념 뒤 1 + 2 × 끝난 묶음 / 묶음 수, 대기 0.
//   잡: ⌊95 × 파일 평균 / 100⌋ — 100 은 잡 성공(QueueJobRepository.succeed)에서만. 올릴 때만 저장(raiseProgress, 원자적).
// 등록기가 메시지 하나를 처리할 때마다 부른다. 실패는 진행률 표시만 늦을 뿐이라 삼킨다.
@Slf4j
@Component
public class QueueProgress {

    private static final int BEFORE_FOLDER_SAVED = 95;

    private final GenerationChunkingRepository chunkings;
    private final GenerationChunkRepository chunks;
    private final QuizGenerationJobProgressRepository progressRepository;

    public QueueProgress(GenerationChunkingRepository chunkings, GenerationChunkRepository chunks,
                         QuizGenerationJobProgressRepository progressRepository) {
        this.chunkings = chunkings;
        this.chunks = chunks;
        this.progressRepository = progressRepository;
    }

    public void report(String jobId) {
        try {
            List<Integer> files = new ArrayList<>();
            for (GenerationChunking chunking : chunkings.findAllByJob(jobId)) {
                List<GenerationChunk> fileChunks = chunking.status() == GenerationChunking.Status.CHUNKED
                        ? chunks.findAllByFile(chunking.jobId(), chunking.fileId()) : List.of();
                files.add(filePercent(chunking, fileChunks));
            }
            if (!files.isEmpty()) {
                progressRepository.raiseProgress(jobId, jobPercent(files));
            }
        } catch (RuntimeException e) {
            log.warn("큐 잡 진행률 갱신 실패 [job={}]", jobId, e);
        }
    }

    static int filePercent(GenerationChunking chunking, List<GenerationChunk> fileChunks) {
        return switch (chunking.status()) {
            case PREPARING -> 0;
            case TRANSCRIBING, CHUNKING -> {
                int total = chunking.windowsTotal() == null || chunking.windowsTotal() == 0 ? 1 : chunking.windowsTotal();
                int finished = Math.max(chunking.windowsDone() + chunking.windowsFailed(), chunking.nextWindow());
                yield 5 + 40 * Math.min(finished, total) / total;
            }
            case CHUNKED -> {
                if (chunking.chunksTotal() == 0) {
                    yield 50;
                }
                double steps = fileChunks.stream().mapToDouble(QueueProgress::chunkSteps).sum();
                yield (int) Math.floor(50 + 50 * steps / (3.0 * chunking.chunksTotal()));
            }
            default -> 100;
        };
    }

    static int jobPercent(List<Integer> files) {
        if (files.isEmpty()) {
            return 0;
        }
        long sum = files.stream().mapToLong(Integer::longValue).sum();
        return (int) (BEFORE_FOLDER_SAVED * sum / (100L * files.size()));
    }

    private static double chunkSteps(GenerationChunk chunk) {
        if (chunk.status().terminal()) {
            return 3;
        }
        if (chunk.status() == GenerationChunk.Status.CONCEPTED && chunk.batchesTotal() > 0) {
            return 1 + 2.0 * chunk.batchesDone() / chunk.batchesTotal();
        }
        return 0;
    }
}
