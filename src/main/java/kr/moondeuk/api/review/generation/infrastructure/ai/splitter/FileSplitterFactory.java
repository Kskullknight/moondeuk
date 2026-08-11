package kr.moondeuk.api.review.generation.infrastructure.ai.splitter;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.MarkdownHeaderSplitStrategy;
import org.springframework.stereotype.Component;

@Component
public class FileSplitterFactory {

    private final S3ContentReader contentReader;

    // 파라미터 이름 s3ContentReader가 BedrockConfig의 프리사인 불요 private reader 빈을 선택한다
    public FileSplitterFactory(S3ContentReader s3ContentReader) {
        this.contentReader = s3ContentReader;
    }

    public FileSplitter create(FileType fileType) {
        return switch (fileType) {
            case MD -> new MarkdownSplitter(contentReader, new MarkdownHeaderSplitStrategy());
            case PDF -> new PdfSplitter();
        };
    }
}
