package kr.moondeuk.api.review.generation.infrastructure.ai.splitter;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.SplitStrategy;

import java.nio.charset.StandardCharsets;
import java.util.List;

// 마크다운(노션 유래 콘텐츠 포함) 전용 스플리터. 콘텐츠를 내려받아 전략에 넘기는 조합만 맡는다.
public class MarkdownSplitter implements FileSplitter {

    private final S3ContentReader contentReader;
    private final SplitStrategy strategy;

    public MarkdownSplitter(S3ContentReader contentReader, SplitStrategy strategy) {
        this.contentReader = contentReader;
        this.strategy = strategy;
    }

    @Override
    public List<Chunk> splitFile(Content content) {
        String markdown = new String(contentReader.download(content.getUrl()), StandardCharsets.UTF_8);
        return strategy.split(markdown);
    }
}
