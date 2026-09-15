package kr.moondeuk.api.review.generation.infrastructure.ai.splitter;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.MarkdownHeaderHierarchyMergeStrategy;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.MarkdownHeaderSplitStrategy;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.MarkdownSectionCapStrategy;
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
    // 헤더 섹션 하나의 크기 상한 — 병합 앞에서 적용되어 청크(임베딩·세그먼트 재분할의 원자 단위)의 상한을 보장한다 (DEV-441)
    private final int mdSectionMaxChars;

    // 파라미터 이름 s3ContentReader가 BedrockConfig의 프리사인 불요 private reader 빈을 선택한다
    public FileSplitterFactory(S3ContentReader s3ContentReader,
                               @Value("${app.review.split.md-merge-min-chars}") int mdMergeMinChars,
                               @Value("${app.review.split.md-merge-max-chars}") int mdMergeMaxChars,
                               @Value("${app.review.split.md-merge-force-chars}") int mdMergeForceChars,
                               @Value("${app.review.split.md-section-max-chars}") int mdSectionMaxChars) {
        if (mdSectionMaxChars < mdMergeMaxChars) {
            throw new IllegalArgumentException("섹션 상한은 병합 max 이상이어야 합니다: section=" + mdSectionMaxChars
                    + ", mergeMax=" + mdMergeMaxChars);
        }
        this.contentReader = s3ContentReader;
        this.mdMergeMinChars = mdMergeMinChars;
        this.mdMergeMaxChars = mdMergeMaxChars;
        this.mdMergeForceChars = mdMergeForceChars;
        this.mdSectionMaxChars = mdSectionMaxChars;
    }

    public FileSplitter create(FileType fileType) {
        return create(fileType, null, null, null);
    }

    // 미리보기 실험용 오버라이드 — null이면 기본값을 쓴다. PDF는 병합 개념이 없어 오버라이드를 무시한다.
    public FileSplitter create(FileType fileType, Integer minChars, Integer maxChars, Integer forceMergeChars) {
        return switch (fileType) {
            case MD -> new MarkdownSplitter(contentReader, markdownStrategy(minChars, maxChars, forceMergeChars));
            // 평문은 헤더가 없어 섹션 상한 절단이 실제 분할을 맡는다 — 상한을 병합 max 로 낮춰 청크가 3000자 근처로 나오게 한다
            case TXT -> new PlainTextSplitter(contentReader, plainTextStrategy(minChars, maxChars, forceMergeChars));
            // PDF 분할은 전용 경로(PdfSlicingService, DEV-423)가 담당한다 — Chunk가 아닌 PdfSlice 산출
            case PDF, PPT, PPTX -> throw new UnsupportedOperationException("PDF 분할은 pdf-split-preview 경로를 사용한다");
            // 오피스 문서는 이미지 처리가 정해지기 전까지 분할하지 않는다 — 퀴즈 생성은 문서를 통째로 보낸다
            case DOC, DOCX -> throw new UnsupportedOperationException("분할은 마크다운·txt만 지원한다: " + fileType);
        };
    }

    // 헤더 절단 → 섹션 상한 절단 → 계층 병합. 상한 절단이 병합보다 먼저여야 잘린 꼬리 파편을 병합이 흡수한다
    private SplitStrategy markdownStrategy(Integer minChars, Integer maxChars, Integer forceMergeChars) {
        return new MarkdownHeaderHierarchyMergeStrategy(
                new MarkdownSectionCapStrategy(new MarkdownHeaderSplitStrategy(), mdSectionMaxChars),
                minChars != null ? minChars : mdMergeMinChars,
                maxChars != null ? maxChars : mdMergeMaxChars,
                forceMergeChars != null ? forceMergeChars : mdMergeForceChars);
    }

    // 평문: 헤더 절단(섹션 1개) → 섹션 상한 = 병합 max → 병합. 섹션 상한을 md 처럼 6000 으로 두면 청크가 전부 6000자로 굵어져
    // "청크 수 ≥ 개념 수" 원칙(DEV-417)이 깨진다
    private SplitStrategy plainTextStrategy(Integer minChars, Integer maxChars, Integer forceMergeChars) {
        int max = maxChars != null ? maxChars : mdMergeMaxChars;
        return new MarkdownHeaderHierarchyMergeStrategy(
                new MarkdownSectionCapStrategy(new MarkdownHeaderSplitStrategy(), max),
                minChars != null ? minChars : mdMergeMinChars,
                max,
                forceMergeChars != null ? forceMergeChars : mdMergeForceChars);
    }
}
