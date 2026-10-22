package kr.moondeuk.api.review.generation.application.staged;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.application.GenerationModels;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunker;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking.SentenceChunk;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.StagedGeneration;
import kr.moondeuk.api.review.generation.domain.staged.StagedGeneration.Topic;
import kr.moondeuk.api.review.generation.domain.staged.VocabQuizAssembler;
import kr.moondeuk.api.review.generation.exception.ConceptExtractionEmptyException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import lombok.extern.slf4j.Slf4j;

// 운영 STAGED 경로(DEV-627): 워크벤치 단계 파이프라인과 같은 꼬리(문장 청킹 → 청크별 개념·생성·필터)를 실제 생성 잡에 붙인다.
// 입력은 형식별로 한 덩어리 텍스트가 된다 — pdf·ppt·doc·docx 는 창 전사본(쪽마다 <<<PAGE n>>>, docx 는 PdfSlicingService 가 렌더),
// md·txt(노션 포함)는 원문 그대로(쪽 구분 없음 → 근거 쪽수 빈 목록). 옵션·프롬프트는 2026-10-16 실험 기본값, 문항 수 상한·전사 캐시 없음
// — 단, 단어장(VOCAB) 청크 문항은 파일당 VocabQuizAssembler.LIMIT(100)개(DEV-658).
// 청크 실패는 그 청크만 빠지고(StagedChunkRunner 가 FAILED 로 격리), 남은 문항이 없을 때만 파일 실패. 리미터 퍼밋은 단계 리프가 잡는다 —
// 여기서 잡은 채 청크를 기다리면 데드락이다.
@Slf4j
@Component
public class StagedQuizGenerator {

    private final StagedSourceText sourceText;
    private final SentenceChunker sentenceChunker;
    private final StagedChunkRunner chunkRunner;
    private final StagedPrompts prompts;
    private final StagedModels models;
    private final TaskExecutor executor;
    // 트랙 라우터(DEV-630) — 꺼져 있으면 null 을 넘겨 청크 러너가 현행 프롬프트 그대로 돈다
    private final TrackRouting routing;

    public StagedQuizGenerator(StagedSourceText sourceText,
                               SentenceChunker sentenceChunker,
                               StagedChunkRunner chunkRunner,
                               StagedPromptDefaults promptDefaults,
                               TrackPromptDefaults trackPromptDefaults,
                               GenerationModels generationModels,
                               @Value("${app.review.generation.pdf.transcribe.model-id}") String transcribeModelId,
                               @Value("${app.review.generation.staged.router.enabled:false}") boolean routerEnabled,
                               @Qualifier("virtualTaskExecutor") TaskExecutor executor) {
        this.sourceText = sourceText;
        this.sentenceChunker = sentenceChunker;
        this.chunkRunner = chunkRunner;
        this.prompts = promptDefaults.defaults();
        // 새 모델 프로퍼티를 두지 않는다 — 전사는 운영 전사 모델, 개념·생성·필터는 운영 생성 모델(DEV-596 역할별 해석)
        this.models = new StagedModels(null, null, null, null).resolve(transcribeModelId, generationModels.generation());
        this.executor = executor;
        this.routing = routerEnabled ? TrackRouting.from(trackPromptDefaults) : null;
    }

    public StagedGeneration generate(Content content) {
        return generate(content, StagedProgress.NONE);
    }

    // 진행률(DEV-655) — 원문은 다운로드 후 준비를, 청킹 후 청크 수를 알리고, 전사 단계·청크 러너에 같은 진행률을 넘긴다
    public StagedGeneration generate(Content content, StagedProgress progress) {
        StagedOptions options = StagedOptions.defaults();
        String text = sourceText.read(content, options, prompts, models.transcribe(), progress);
        if (text.isBlank()) {
            throw new EmptyQuizSourceException();
        }
        SentenceChunking chunking = chunk(text, options);
        progress.chunked(chunking.chunks().size());

        List<CompletableFuture<ChunkOutcome>> futures = new ArrayList<>();
        for (SentenceChunk chunk : chunking.chunks()) {
            List<Fragment> sentences = chunking.sentences().subList(chunk.sentenceStart(), chunk.sentenceEnd());
            futures.add(CompletableFuture.supplyAsync(() -> chunkRunner.run(chunk.index(), chunk.text(), sentences,
                    prompts, models, options.maxConceptsPerChunk(), options.quizzesPerConcept(),
                    options.keepPerConcept(), routing, progress), executor));
        }
        List<ChunkOutcome> outcomes = futures.stream().map(CompletableFuture::join).toList();
        // 단어장 청크(DEV-658)는 청크 러너가 단어 항목만 담았다 — 파일 전체에서 100개를 골라 템플릿 문항으로 채운다
        outcomes = VocabQuizAssembler.apply(outcomes, Set.of(), VocabQuizAssembler.seedOf(content.getId()));
        return assemble(content, chunking, outcomes);
    }

    // 문장이 하나도 안 나오는 원문(기호뿐 등)은 빈 자료와 같다 — 청커는 IllegalStateException 으로 알린다
    private SentenceChunking chunk(String text, StagedOptions options) {
        SentenceChunking chunking;
        try {
            chunking = sentenceChunker.chunk(List.of(Chunk.of(text)), options.chunk());
        } catch (IllegalStateException e) {
            throw new EmptyQuizSourceException();
        }
        if (chunking.chunks().isEmpty()) {
            throw new EmptyQuizSourceException();
        }
        return chunking;
    }

    private static StagedGeneration assemble(Content content, SentenceChunking chunking, List<ChunkOutcome> outcomes) {
        List<Topic> topics = new ArrayList<>();
        int skipped = 0;
        int failed = 0;
        int unmatched = 0;
        for (int i = 0; i < outcomes.size(); i++) {
            ChunkOutcome outcome = outcomes.get(i);
            unmatched += outcome.unmatched();
            if (outcome.status() == ChunkStatus.SKIPPED) {
                skipped++;
            } else if (outcome.status() == ChunkStatus.FAILED) {
                failed++;
                log.warn("단계 생성 청크 실패 [content={}, chunk={}, stage={}, error={}]", content.getId(),
                        outcome.index(), outcome.stage(), outcome.error());
            } else {
                SentenceChunk chunk = chunking.chunks().get(i);
                List<Fragment> sentences = chunking.sentences().subList(chunk.sentenceStart(), chunk.sentenceEnd());
                topics.add(Topic.of(outcome.index(), outcome.title(), outcome.learningGoal(),
                        StagedGeneration.sourceTextOf(sentences, chunk.text()), outcome.concepts(), outcome.kept(),
                        outcome.knowledgeType()));
            }
        }
        StagedGeneration generation = new StagedGeneration(topics);
        int quizzes = generation.quizzes().size();
        log.info("단계 생성 완료 [content={}, chunks={}, completed={}, skipped={}, failed={}, quizzes={}, unmatched={}]",
                content.getId(), outcomes.size(), topics.size(), skipped, failed, quizzes, unmatched);
        if (skipped == outcomes.size()) {
            throw new ConceptExtractionEmptyException();
        }
        if (quizzes == 0) {
            throw new NoValidQuizException();
        }
        return generation;
    }
}
