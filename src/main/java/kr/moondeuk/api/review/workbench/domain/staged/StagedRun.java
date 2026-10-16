package kr.moondeuk.api.review.workbench.domain.staged;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.workbench.application.staged.StagedModels;
import kr.moondeuk.api.review.workbench.application.staged.StagedOptions;
import kr.moondeuk.api.review.workbench.application.staged.StagedPrompts;
import kr.moondeuk.api.review.workbench.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.workbench.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.workbench.domain.staged.ChunkOutcome.GeneratedQuiz;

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
        Transcription transcription,
        Chunking chunking,
        List<ChunkOutcome> chunks,
        Instant createdAt,
        Instant finishedAt,
        String error,
        String persistError
) {

    public enum StagedStatus { RUNNING, COMPLETED, FAILED }

    // 전사 창 하나 — chars 는 받아 적은 글자 수, blank 는 빈 창(전사본에서 제외)
    // returnedPages: 창 호출 응답의 페이지 항목 수(모르면 -1). perPage: 항목 수가 보낸 쪽수보다 적어(모델이 페이지를 건너뜀) 쪽별로
    // 다시 전사했는지 — 그러면 chars·durationMs 는 쪽별 재전사 결과·합계
    public record Window(int pageStart, int pageEnd, int chars, boolean blank, long durationMs, int returnedPages,
                         boolean perPage) {

        public Window(int pageStart, int pageEnd, int chars, boolean blank, long durationMs) {
            this(pageStart, pageEnd, chars, blank, durationMs, -1, false);
        }
    }

    // 전사 단계 산출물 — text 는 비지 않은 창을 빈 줄로 이어 붙인 전사본 1개
    public record Transcription(List<Window> windows, String text, int chars, long durationMs,
                                List<LlmCallRecord> calls) {
        public Transcription {
            windows = windows == null ? List.of() : List.copyOf(windows);
            calls = calls == null ? List.of() : List.copyOf(calls);
        }
    }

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

    // 실행 조건 — 기본값이 채워진 옵션·모델·프롬프트 6종(결과 파일만으로 재현 가능하게)
    public record Settings(StagedOptions options, StagedModels models, StagedPrompts prompts) {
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
    // removed 는 필터 탈락 + 상한 초과(overflow) 합, overflow 는 그중 상한 초과만
    public record Summary(int chunks, int completed, int failed, int skipped, int generated, int kept, int removed,
                          int dropped, int overflow) {
    }

    public StagedRun {
        chunks = chunks == null ? List.of() : List.copyOf(chunks);
    }

    public static StagedRun start(String runId, String memberId, String fileId, String label, Settings settings,
                                  Instant now) {
        return new StagedRun(runId, memberId, fileId, label, settings, StagedStatus.RUNNING, null, null, List.of(),
                now, null, null, null);
    }

    public StagedRun withTranscription(Transcription transcription) {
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
                }
                case FAILED -> failed++;
                case SKIPPED -> skipped++;
                default -> {
                }
            }
        }
        return new Summary(chunks.size(), completed, failed, skipped, generated, kept, removed, dropped, overflow);
    }
}
