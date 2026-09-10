package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.exception.PdfParseException;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PagePdfSlicer;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceStore;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

// PDF 분할 프리뷰(DEV-423) — 페이지를 바이트 예산(또는 고정 페이지 수)으로 묶은 부분 PDF를 만들고,
// 파생 슬라이스 PDF + manifest를 S3에 남긴다(후속 생성에서 재분할 없이 재사용).
// 원본은 임시 파일로 받아 파일 기반으로 파싱한다(대형 PDF 힙 억제). 처리 후 임시 파일은 삭제한다.
@Service
public class PdfSplitPreviewService {

    private final ContentRepository contentRepository;
    private final S3ContentReader contentReader;
    private final PdfSliceStore sliceStore;
    private final long defaultMaxSliceBytes;

    // 파라미터 이름 s3ContentReader가 BedrockConfig의 프리사인 불요 private reader 빈을 선택한다
    public PdfSplitPreviewService(ContentRepository contentRepository,
                                  S3ContentReader s3ContentReader,
                                  PdfSliceStore sliceStore,
                                  @Value("${app.review.split.pdf-max-slice-bytes}") long defaultMaxSliceBytes) {
        this.contentRepository = contentRepository;
        this.contentReader = s3ContentReader;
        this.sliceStore = sliceStore;
        this.defaultMaxSliceBytes = defaultMaxSliceBytes;
    }

    public PdfSplitPreviewResult preview(String memberId, String fileId,
                                         Long maxSliceBytes, Integer pagesPerSlice) {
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
        PdfSliceParams params = PdfSliceParams.of(maxSliceBytes, pagesPerSlice, defaultMaxSliceBytes);

        Path tempFile = downloadToTempFile(content.getUrl());
        try (PDDocument document = load(tempFile)) {
            String previewId = UUID.randomUUID().toString();
            List<PdfSliceArtifact> slices = new PagePdfSlicer(sliceStore)
                    .slice(document, params, memberId, previewId);
            return new PdfSplitPreviewResult(previewId, slices);
        } catch (IOException e) {
            throw new PdfProcessingException("PDF 문서를 닫는 중 실패했습니다", e);
        } finally {
            deleteQuietly(tempFile);
        }
    }

    private Path downloadToTempFile(String url) {
        try {
            Path tempFile = Files.createTempFile("pdf-split-preview-", ".pdf");
            try {
                Files.write(tempFile, contentReader.download(url));
                return tempFile;
            } catch (RuntimeException e) {
                deleteQuietly(tempFile);
                throw e;
            }
        } catch (IOException e) {
            throw new UncheckedIOException("PDF 임시 파일 생성에 실패했습니다", e);
        }
    }

    // 비밀번호 없이 열리지 않는 문서(사용자 비밀번호)만 거부한다 — 소유자 비밀번호만 걸린 문서는 빈 비밀번호로 열리며
    // Bedrock도 정상 처리하므로 허용한다(2026-09-10 Converse 실측). 산출 슬라이스는 새 문서라 암호화가 남지 않는다.
    private static PDDocument load(Path tempFile) {
        try {
            return Loader.loadPDF(tempFile.toFile());
        } catch (InvalidPasswordException e) {
            throw new PdfParseException("비밀번호로 보호된 PDF는 지원하지 않습니다", e);
        } catch (IOException e) {
            throw new PdfParseException("PDF를 열 수 없습니다 (손상되었거나 PDF가 아닌 파일)", e);
        }
    }

    private static void deleteQuietly(Path tempFile) {
        try {
            Files.deleteIfExists(tempFile);
        } catch (IOException ignored) {
            // 임시 파일 삭제 실패는 결과에 영향이 없다 — OS 정리에 맡긴다
        }
    }
}
