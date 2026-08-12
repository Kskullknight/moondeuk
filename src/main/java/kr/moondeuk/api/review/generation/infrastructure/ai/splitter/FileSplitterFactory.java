package kr.moondeuk.api.review.generation.infrastructure.ai.splitter;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.MarkdownHeaderHierarchyMergeStrategy;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.MarkdownHeaderSplitStrategy;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.SplitStrategy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class FileSplitterFactory {

    private final S3ContentReader contentReader;
    // 문자 수 기준 — min 미만이면 자잘한 섹션으로 보고 병합을 시도하고, 병합 결과는 max를 넘지 않는다.
    // force 미만 파편은 봉인·max를 무시하고 이웃에 무조건 흡수한다 (0 ≤ force ≤ min, 0이면 끔)
    private final int mdMergeMinChars;
    private final int mdMergeMaxChars;
    private final int mdMergeForceChars;

    // 파라미터 이름 s3ContentReader가 BedrockConfig의 프리사인 불요 private reader 빈을 선택한다
    public FileSplitterFactory(S3ContentReader s3ContentReader,
                               @Value("${app.review.split.md-merge-min-chars}") int mdMergeMinChars,
                               @Value("${app.review.split.md-merge-max-chars}") int mdMergeMaxChars,
                               @Value("${app.review.split.md-merge-force-chars}") int mdMergeForceChars) {
        this.contentReader = s3ContentReader;
        this.mdMergeMinChars = mdMergeMinChars;
        this.mdMergeMaxChars = mdMergeMaxChars;
        this.mdMergeForceChars = mdMergeForceChars;
    }

    public FileSplitter create(FileType fileType) {
        return create(fileType, null, null, null);
    }

    // 미리보기 실험용 오버라이드 — null이면 기본값을 쓴다. PDF는 병합 개념이 없어 오버라이드를 무시한다.
    public FileSplitter create(FileType fileType, Integer minChars, Integer maxChars, Integer forceMergeChars) {
        return switch (fileType) {
            case MD -> new MarkdownSplitter(contentReader, markdownStrategy(minChars, maxChars, forceMergeChars));
            // PDF 분할은 전용 프리뷰 경로(PdfSplitPreviewService, DEV-423)가 담당한다 — Chunk가 아닌 PdfSlice 산출
            case PDF -> throw new UnsupportedOperationException("PDF 분할은 pdf-split-preview 경로를 사용한다");
        };
    }

    // 실험용 — 콘텐츠 다운로드 없이 마크다운 분할 전략만 노출 (원문 직접 입력 경로)
    public SplitStrategy markdownStrategy(Integer minChars, Integer maxChars, Integer forceMergeChars) {
        return new MarkdownHeaderHierarchyMergeStrategy(new MarkdownHeaderSplitStrategy(),
                minChars != null ? minChars : mdMergeMinChars,
                maxChars != null ? maxChars : mdMergeMaxChars,
                forceMergeChars != null ? forceMergeChars : mdMergeForceChars);
    }
}
