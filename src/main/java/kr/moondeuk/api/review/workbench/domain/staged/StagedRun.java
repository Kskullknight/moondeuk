package kr.moondeuk.api.review.workbench.domain.staged;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.staged.StagedModels;
import kr.moondeuk.api.review.generation.application.staged.StagedOptions;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.domain.staged.StagedTranscription;

// 단계 파이프라인 실행 1건 — 불변. 전사 → 청킹 → 청크 결과 순으로 채워지고 전이는 새 인스턴스를 만들어 레지스트리가 원자 교체한다
// (청크 병렬 실행이 서로의 갱신을 덮지 않게). chunks 는 청크 번호(1-base) 순서를 보존하고 청킹 반영 시 모두 RUNNING 으로 채워진다.
// 통과 문항(quizzes)·요약(summary)은 저장하지 않고 조회 때 계산한다 — 응답 조립과 파일 덤프가 같은 값을 쓴다.
public record StagedRun(
        String runId,
        String memberId,
        String fileId,
        String label,
        Settings settings,
        StagedStatus status,
        StagedTranscription transcription,
        Chunking chunking,
        List<ChunkOutcome> chunks,
        Instant createdAt,
        Instant finishedAt,
        String error,
        String persistError
) {

    public enum StagedStatus { RUNNING, COMPLETED, FAILED }

    // 청크 하나의 원문 — index 1-base, sentenceStart/End 는 문장 범위 [start, end) 0-base
    public record ChunkText(int index, int chars, int sentenceStart, int sentenceEnd, String text) {
    }

    // 문장 청킹 산출물 — 거리·임계·컷은 추적용
    public record Chunking(int sentenceCount, double threshold, double percentile, List<Double> distances,
                           List<Integer> finalCuts, List<ChunkText> chunks) {
        public Chunking {
            distances = distances == null ? List.of() : List.copyOf(distances);
            finalCuts = finalCuts == null ? List.of() : List.copyOf(finalCuts);
            chunks = chunks == null ? List.of() : List.copyOf(chunks);
        }
    }

    // 실행 조건 — 기본값이 채워진 옵션·모델·프롬프트 6종(결과 파일만으로 재현 가능하게). router 는 트랙 라우터 사용 여부(DEV-630) —
    // 켜면 route 프롬프트·트랙 묶음은 서버 기본값이고, 요청의 개념·생성 사용자·필터 프롬프트 편집값은 트랙 묶음이 덮어쓴다.
    // 필드가 없는 옛 실행 파일은 false 로 읽힌다
    public record Settings(StagedOptions options, StagedModels models, StagedPrompts prompts, boolean router) {

        public Settings(StagedOptions options, StagedModels models, StagedPrompts prompts) {
            this(options, models, prompts, false);
        }
    }

    // 최종 통과 문항 — conceptName 은 conceptIndex 로 찾은 이름(범위 밖이면 null). evidence·pages·evidenceMatched 는 GeneratedQuiz 와 같다
    public record FinalQuiz(int chunkIndex, Integer conceptIndex, String conceptName, String question, String answer,
                            List<String> choices, String evidence, List<Integer> pages, boolean evidenceMatched) {
        public FinalQuiz {
            evidence = evidence == null ? "" : evidence;
            pages = pages == null ? List.of() : List.copyOf(pages);
        }

        public FinalQuiz(int chunkIndex, Integer conceptIndex, String conceptName, String question, String answer,
                         List<String> choices) {
            this(chunkIndex, conceptIndex, conceptName, question, answer, choices, "", List.of(), false);
        }
    }

    // generated·kept·removed 는 COMPLETED 청크 기준(generated = kept + removed; 실패 청크의 부분 산출물은 제외),
    // dropped 는 모든 청크의 정제 탈락 수 합
    // removed 는 필터 탈락 + 상한 초과(overflow) + 근거 미매칭(unmatched) 합, overflow·unmatched 는 그중 각각만
    public record Summary(int chunks, int completed, int failed, int skipped, int generated, int kept, int removed,
                          int dropped, int overflow, int unmatched) {
    }

    public StagedRun {
        chunks = chunks == null ? List.of() : List.copyOf(chunks);
    }

    public static StagedRun start(String runId, String memberId, String fileId, String label, Settings settings,
                                  Instant now) {
        return new StagedRun(runId, memberId, fileId, label, settings, StagedStatus.RUNNING, null, null, List.of(),
                now, null, null, null);
    }

    public StagedRun withTranscription(StagedTranscription transcription) {
        return new StagedRun(runId, memberId, fileId, label, settings, status, transcription, chunking, chunks,
                createdAt, finishedAt, error, persistError);
    }

    // 청크 목록이 정해지는 순간 청크마다 RUNNING 결과를 만든다 — 폴링 UI 가 n/m 진행을 본다
    public StagedRun withChunking(Chunking chunking) {
        List<ChunkOutcome> running = new ArrayList<>(chunking.chunks().size());
        for (ChunkText chunk : chunking.chunks()) {
            running.add(ChunkOutcome.running(chunk.index()));
        }
        return new StagedRun(runId, memberId, fileId, label, settings, status, transcription, chunking, running,
                createdAt, finishedAt, error, persistError);
    }

    // 같은 번호의 청크 결과를 교체한다 — 없는 번호는 오케스트레이션 버그라 거부
    public StagedRun withChunk(ChunkOutcome outcome) {
        List<ChunkOutcome> next = new ArrayList<>(chunks);
        boolean replaced = false;
        for (int i = 0; i < next.size(); i++) {
            if (next.get(i).index() == outcome.index()) {
                next.set(i, outcome);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            throw new IllegalArgumentException("없는 청크 번호: " + outcome.index());
        }
        return new StagedRun(runId, memberId, fileId, label, settings, status, transcription, chunking, next,
                createdAt, finishedAt, error, persistError);
    }

    public StagedRun completed(Instant now) {
        return new StagedRun(runId, memberId, fileId, label, settings, StagedStatus.COMPLETED, transcription, chunking,
                chunks, createdAt, now, error, persistError);
    }

    public StagedRun failed(String error, Instant now) {
        return new StagedRun(runId, memberId, fileId, label, settings, StagedStatus.FAILED, transcription, chunking,
                chunks, createdAt, now, error, persistError);
    }

    public StagedRun withPersistError(String persistError) {
        return new StagedRun(runId, memberId, fileId, label, settings, status, transcription, chunking, chunks,
                createdAt, finishedAt, error, persistError);
    }

    public boolean isOwnedBy(String memberId) {
        return this.memberId != null && this.memberId.equals(memberId);
    }

    // 통과 문항 — COMPLETED 청크의 kept() 를 청크 순·생성 순으로
    public List<FinalQuiz> quizzes() {
        List<FinalQuiz> result = new ArrayList<>();
        for (ChunkOutcome chunk : chunks) {
            for (GeneratedQuiz quiz : chunk.kept()) {
                String conceptName = quiz.conceptIndex() == null ? null : chunk.concepts().stream()
                        .filter(c -> c.index() == quiz.conceptIndex()).map(ChunkOutcome.Concept::name)
                        .findFirst().orElse(null);
                result.add(new FinalQuiz(chunk.index(), quiz.conceptIndex(), conceptName, quiz.question(),
                        quiz.answer(), quiz.choices(), quiz.evidence(), quiz.pages(), quiz.evidenceMatched()));
            }
        }
        return List.copyOf(result);
    }

    public Summary summary() {
        int completed = 0;
        int failed = 0;
        int skipped = 0;
        int generated = 0;
        int kept = 0;
        int removed = 0;
        int dropped = 0;
        int overflow = 0;
        int unmatched = 0;
        for (ChunkOutcome chunk : chunks) {
            dropped += chunk.dropped();
            switch (chunk.status()) {
                case COMPLETED -> {
                    completed++;
                    generated += chunk.generated().size();
                    int keptHere = chunk.kept().size();
                    kept += keptHere;
                    removed += chunk.generated().size() - keptHere;
                    overflow += (int) chunk.verdicts().stream().filter(FilterVerdict::overflow).count();
                    unmatched += chunk.unmatched();
                }
                case FAILED -> failed++;
                case SKIPPED -> skipped++;
                default -> {
                }
            }
        }
        return new Summary(chunks.size(), completed, failed, skipped, generated, kept, removed, dropped, overflow,
                unmatched);
    }
}
