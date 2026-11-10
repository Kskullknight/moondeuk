package kr.moondeuk.api.review.generation.queue.application;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository.ProgressGroup;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobProgressRepository;
import lombok.extern.slf4j.Slf4j;

// 큐 경로 진행률(DEV-694) — 기존 단계 진행률(StagedProgress, DEV-655)과 같은 구간을 메모리 대신 DB 카운터로 계산한다.
//   파일: 준비 0 · 창 전사 5 + 40 × 끝난 창 / 창 수 · 청킹 끝(CHUNKED) 50 + 50 × 청크 단계 / (3 × 청크 수) · 모든 청크 끝·마무리·종결 100.
//   청크 단계: 끝난 청크 3, 개념 뒤 1 + 2 × 끝난 묶음 / 묶음 수, 대기 0.
//   잡: ⌊95 × 파일 평균 / 100⌋ — 100 은 잡 성공(QueueJobRepository.succeed)에서만. 올릴 때만 저장(raiseProgress, 원자적).
// 등록기가 메시지 하나를 처리할 때마다 부른다. 실패는 진행률 표시만 늦을 뿐이라 삼킨다.
// 청크 단계는 청크 행을 읽지 않고 (파일, 상태, 묶음 카운터)별 개수 집계 한 번으로 계산한다(DEV-705) — 메시지마다 파일 전 청크의
// 본문(mediumtext)을 읽던 비용(125쪽 ≈ 0.5MB/메시지)을 없앤다. 수치는 청크 목록 기반(filePercent(…, List))과 같다.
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
            List<GenerationChunking> jobFiles = chunkings.findAllByJob(jobId);
            if (jobFiles.isEmpty()) {
                return;
            }
            boolean anyChunked = jobFiles.stream().anyMatch(chunking -> chunking.status() == GenerationChunking.Status.CHUNKED);
            Map<String, Double> steps = anyChunked ? stepsByFile(chunks.progressGroupsByJob(jobId)) : Map.of();
            List<Integer> files = new ArrayList<>(jobFiles.size());
            for (GenerationChunking chunking : jobFiles) {
                files.add(filePercent(chunking, steps.getOrDefault(chunking.fileId(), 0.0)));
            }
            progressRepository.raiseProgress(jobId, jobPercent(files));
        } catch (RuntimeException e) {
            log.warn("큐 잡 진행률 갱신 실패 [job={}]", jobId, e);
        }
    }

    // 파일별 청크 단계 합 — 집계 묶음마다 (단계 × 개수)
    static Map<String, Double> stepsByFile(List<ProgressGroup> groups) {
        Map<String, Double> steps = new HashMap<>();
        for (ProgressGroup group : groups) {
            steps.merge(group.fileId(), group.count() * chunkSteps(group.status(), group.batchesTotal(), group.batchesDone()),
                    Double::sum);
        }
        return steps;
    }

    // 청크 목록 기반 — 집계 기반과 같은 값이어야 한다(테스트가 동치를 고정)
    static int filePercent(GenerationChunking chunking, List<GenerationChunk> fileChunks) {
        return filePercent(chunking, fileChunks.stream().mapToDouble(QueueProgress::chunkSteps).sum());
    }

    static int filePercent(GenerationChunking chunking, double chunkSteps) {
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
                yield (int) Math.floor(50 + 50 * chunkSteps / (3.0 * chunking.chunksTotal()));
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
        return chunkSteps(chunk.status(), chunk.batchesTotal(), chunk.batchesDone());
    }

    private static double chunkSteps(GenerationChunk.Status status, int batchesTotal, int batchesDone) {
        if (status.terminal()) {
            return 3;
        }
        if (status == GenerationChunk.Status.CONCEPTED && batchesTotal > 0) {
            return 1 + 2.0 * batchesDone / batchesTotal;
        }
        return 0;
    }
}
