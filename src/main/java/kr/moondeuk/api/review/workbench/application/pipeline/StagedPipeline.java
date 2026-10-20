package kr.moondeuk.api.review.workbench.application.pipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunkOptions;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunker;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking.SentenceChunk;
import kr.moondeuk.api.review.generation.application.staged.StagedChunkRunner;
import kr.moondeuk.api.review.generation.application.staged.StagedModels;
import kr.moondeuk.api.review.generation.application.staged.StagedOptions;
import kr.moondeuk.api.review.generation.application.staged.StagedPromptDefaults;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import lombok.extern.slf4j.Slf4j;

// 워크벤치 슬롯용 단계 파이프라인 — 단계 파이프라인 탭(/api/dev/staged)과 같은 꼬리(문장 청킹 → 청크별 개념 → 생성 → LLM 필터)를
// 다른 파이프라인과 같은 문서·전사로 나란히 비교한다. 전사는 워크벤치가 밖에서 1회 하므로 전사 프롬프트·창은 바꿀 수 없고(슬롯은
// transcribeModelId 만), 그 외 청킹 옵션·개념 상한·개념당 생성/유지 수·모델 3종·프롬프트 6종(개념·생성·필터 × 시스템·사용자)은
// 슬롯 옵션으로 받는다. 청크 하나의 실패는 그 청크만 비우고 meta.chunkErrors 에 남긴다(실험이 통째로 죽지 않게).
@Slf4j
@Component
public class StagedPipeline implements QuizPipeline {

    static final String ID = "staged";

    private final SentenceChunker chunker;
    private final StagedChunkRunner chunkRunner;
    private final StagedPromptDefaults promptDefaults;
    private final TaskExecutor executor;

    public StagedPipeline(SentenceChunker chunker, StagedChunkRunner chunkRunner, StagedPromptDefaults promptDefaults,
                          @Qualifier("virtualTaskExecutor") TaskExecutor executor) {
        this.chunker = chunker;
        this.chunkRunner = chunkRunner;
        this.promptDefaults = promptDefaults;
        this.executor = executor;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
        SentenceChunkOptions chunkOptions = context.sentenceChunkOptions();
        int maxConcepts = context.intOption("maxConceptsPerChunk", StagedOptions.DEFAULT_MAX_CONCEPTS_PER_CHUNK);
        int perConcept = context.intOption("quizzesPerConcept", StagedOptions.DEFAULT_QUIZZES_PER_CONCEPT);
        Integer keepPerConcept = context.intOptionOrNull("keepPerConcept");
        if (maxConcepts < 1 || perConcept < 1 || (keepPerConcept != null && keepPerConcept < 1)) {
            throw new IllegalArgumentException("maxConceptsPerChunk·quizzesPerConcept 는 1 이상, keepPerConcept 는 비우거나 1 이상: "
                    + maxConcepts + ", " + perConcept + ", " + keepPerConcept);
        }
        StagedPrompts prompts = new StagedPrompts(null, null,
                context.stringOption("conceptSystem", null), context.stringOption("conceptUser", null),
                context.stringOption("generateSystem", null), context.stringOption("generateUser", null),
                context.stringOption("filterSystem", null), context.stringOption("filterUser", null))
                .withDefaults(promptDefaults.defaults());
        // 필터 모델은 슬롯 옵션 filterModelId, 비면 생성 모델(개념·판정 모델과 같은 후퇴 규칙)
        StagedModels models = new StagedModels(null, context.conceptModel(), context.generationModel(),
                context.stringOption("filterModelId", context.generationModel()));

        SentenceChunking chunking = chunker.chunk(chunks, chunkOptions);
        List<CompletableFuture<ChunkOutcome>> futures = new ArrayList<>();
        for (SentenceChunk chunk : chunking.chunks()) {
            List<Fragment> sentences = chunking.sentences().subList(chunk.sentenceStart(), chunk.sentenceEnd());
            futures.add(CompletableFuture.supplyAsync(() -> chunkRunner.run(chunk.index(), chunk.text(), sentences,
                    prompts, models, maxConcepts, perConcept, keepPerConcept), executor));
        }
        List<ChunkOutcome> outcomes;
        try {
            outcomes = futures.stream().map(CompletableFuture::join).toList();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
        PipelineResult result = StagedResults.build(chunking, outcomes, prompts, promptDefaults.defaults(), models,
                maxConcepts, perConcept, keepPerConcept);
        log.info("슬롯 단계 파이프라인 완료 [chunks={}, quizzes={}, removed={}]", outcomes.size(),
                result.quizzes().size(), ((List<?>) result.meta().get("removedQuizzes")).size());
        return result;
    }
}
