package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;

import java.util.List;

// 실제 절단을 담당하는 계약. Splitter는 콘텐츠 읽기와 전략 조합만 맡는다.
public interface SplitStrategy {

    List<Chunk> split(String text);
}
