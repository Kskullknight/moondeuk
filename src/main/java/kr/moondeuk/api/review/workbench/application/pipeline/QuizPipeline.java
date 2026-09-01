package kr.moondeuk.api.review.workbench.application.pipeline;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;

import java.util.List;

// 비교 대상 파이프라인의 계약 — 같은 청크를 받아 같은 형태의 결과를 낸다.
// 분할은 워크벤치가 1회 하고 공유하므로 파이프라인은 "청크 이후"만 담당한다 (분할 차이가 결과 차이에 섞이지 않게).
// 새 파이프라인(예: 클러스터링 DEV-417)은 이 인터페이스를 구현한 @Component만 추가하면 자동 등록된다.
public interface QuizPipeline {

    // 요청의 pipelines 배열에 쓰이는 식별자 — "v4" | "structural" | "refine" | "semantic" | ...
    String id();

    PipelineResult run(List<Chunk> chunks, PipelineContext context);
}
