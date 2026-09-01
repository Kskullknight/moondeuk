package kr.moondeuk.api.review.generation.infrastructure.ai.splitter;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;

import java.util.List;

public interface FileSplitter {

    List<Chunk> splitFile(Content content);
}
