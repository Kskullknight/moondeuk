package kr.moondeuk.api.review.workbench.application.pipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.SegmentQuizGenerator;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration.SegmentQuizzes;
import kr.moondeuk.api.review.generation.application.dto.SegmentSpec;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.sentence.SentenceChunkOptions;
import kr.moondeuk.api.review.workbench.application.sentence.SentenceChunker;
import kr.moondeuk.api.review.workbench.application.sentence.SentenceChunking;
import kr.moondeuk.api.review.workbench.application.sentence.SentenceChunking.SentenceChunk;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.Group;
import kr.moondeuk.api.review.workbench.domain.Provenance;

// 문장 파이프라인 — SentenceChunker 로 문장 임베딩 임계 청킹을 한 뒤 청크마다 원문으로 직접 생성한다(글자 수 비례 배분,
// 요약·중요도·개념 추출 LLM 없음 — 청킹 방식의 효과만 남는다). 공유 임베딩(원본 청크 기준)은 쓰지 않는다.
// 출처·그룹은 문장이 속한 원본 청크 인덱스로 투영한다(개념 실험과 같은 규약). 청킹 자체는 미리보기 API(추적 탭)와 같은 코드다.
@Component
public class SentencePipeline implements QuizPipeline {

    private final SentenceChunker chunker;
    private final SegmentQuizGenerator generator;

    public SentencePipeline(SentenceChunker chunker, SegmentQuizGenerator generator) {
        this.chunker = chunker;
        this.generator = generator;
    }

    @Override
    public String id() {
        return "sentence";
    }

    @Override
    public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
        SentenceChunking chunking = chunker.chunk(chunks, SentenceChunkOptions.from(context));

        // 세그먼트 = 새 청크. 생성기는 "청크 목록 + [i, i+1) 범위" 로 받아 청크 원문을 그대로 쓴다
        List<Chunk> segmentChunks = chunking.chunks().stream().map(c -> Chunk.of(c.text())).toList();
        List<SegmentSpec> specs = IntStream.range(0, segmentChunks.size())
                .mapToObj(i -> new SegmentSpec(i, i + 1, ""))
                .toList();
        SegmentGeneration generation = generator.generateProportional(segmentChunks, specs, context.totalBudget(),
                context.generationModel());

        List<GeneratedQuiz> quizzes = new ArrayList<>();
        List<Group> groups = new ArrayList<>();
        for (SegmentQuizzes segment : generation.segments()) {
            SentenceChunk chunk = chunking.chunks().get(segment.segment() - 1);
            Provenance provenance = Provenance.scattered(chunk.sourceChunks());
            segment.quizzes().forEach(q -> quizzes.add(new GeneratedQuiz(q.question(), q.answer(), q.choices(),
                    provenance)));
            groups.add(new Group(segment.segment(), provenance.chunkStart(), provenance.chunkEnd(), 0, null,
                    segment.allocated(), segment.quizCount(), chunk.sourceChunks()));
        }
        return new PipelineResult(quizzes, groups, generation.calls(), chunking.meta());
    }
}
