package kr.moondeuk.api.review.generation.infrastructure.ai.splitter;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;

import java.util.List;

public class PdfSplitter implements FileSplitter {

    @Override
    public List<Chunk> splitFile(Content content) {
        throw new UnsupportedOperationException("PDF 분할 방식 미확정");
    }
}
