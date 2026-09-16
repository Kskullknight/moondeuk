package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

// PDF 분할 프리뷰(DEV-423) — 페이지를 바이트 예산(또는 고정 페이지 수)으로 묶은 부분 PDF를 만들고,
// 파생 슬라이스 PDF + manifest를 S3에 남긴다(후속 생성에서 재분할 없이 재사용).
// 분할 본체는 PdfSlicingService(운영 생성과 공유) — 이 서비스는 소유권·타입 검사만 맡는다.
@Service
public class PdfSplitPreviewService {

    private final ContentRepository contentRepository;
    private final PdfSlicingService slicingService;
    private final long defaultMaxSliceBytes;

    public PdfSplitPreviewService(ContentRepository contentRepository,
                                  PdfSlicingService slicingService,
                                  @Value("${app.review.split.pdf-max-slice-bytes}") long defaultMaxSliceBytes) {
        this.contentRepository = contentRepository;
        this.slicingService = slicingService;
        this.defaultMaxSliceBytes = defaultMaxSliceBytes;
    }

    public PdfSplitPreviewResult preview(String memberId, String fileId, Long maxSliceBytes, Integer pagesPerSlice) {
        if (fileId == null || fileId.isBlank()) {
            throw new IllegalArgumentException("fileId는 필수입니다");
        }
        Content content = contentRepository.findById(fileId)
                .orElseThrow(() -> new ContentNotFoundException(fileId));
        if (!content.isOwnedBy(memberId)) {
            throw new ContentAccessDeniedException();
        }
        if (content.getFileType() != FileType.PDF) {
            throw new IllegalArgumentException("PDF 분할 미리보기는 PDF 파일만 지원합니다: " + content.getFileType());
        }
        return slicingService.slice(memberId, content,
                PdfSliceParams.of(maxSliceBytes, pagesPerSlice, defaultMaxSliceBytes));
    }
}
