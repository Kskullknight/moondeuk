package kr.moondeuk.api.review.generation.application;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.springframework.stereotype.Service;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.exception.PdfParseException;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PagePdfSlicer;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceStore;

// PDF 페이지 슬라이스 분할의 본체(DEV-423) — 프리뷰와 운영 생성(DEV-422)이 공유한다. 소유권·타입 검사는 호출자 몫.
// 원본은 임시 파일로 받아 파일 기반으로 파싱한다(대형 PDF 힙 억제). 슬라이스 PDF + manifest 를 S3 에 남긴다.
@Service
public class PdfSlicingService {

    private final S3ContentReader contentReader;
    private final PdfSliceStore sliceStore;

    // 파라미터 이름 s3ContentReader가 BedrockConfig의 프리사인 불요 private reader 빈을 선택한다
    public PdfSlicingService(S3ContentReader s3ContentReader, PdfSliceStore sliceStore) {
        this.contentReader = s3ContentReader;
        this.sliceStore = sliceStore;
    }

    public PdfSplitPreviewResult slice(String memberId, Content content, PdfSliceParams params) {
        Path tempFile = downloadToTempFile(content.getUrl());
        try (PDDocument document = load(tempFile)) {
            String previewId = UUID.randomUUID().toString();
            List<PdfSliceArtifact> slices = new PagePdfSlicer(sliceStore).slice(document, params, memberId, previewId);
            return new PdfSplitPreviewResult(previewId, slices);
        } catch (IOException e) {
            throw new PdfProcessingException("PDF 문서를 닫는 중 실패했습니다", e);
        } finally {
            deleteQuietly(tempFile);
        }
    }

    private Path downloadToTempFile(String url) {
        try {
            Path tempFile = Files.createTempFile("pdf-slice-", ".pdf");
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

    // 사용자 비밀번호 PDF만 거부 — 소유자 비밀번호만 걸린 문서는 빈 비밀번호로 열린다(2026-09-10 Converse 실측)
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
