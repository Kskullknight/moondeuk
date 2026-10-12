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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.exception.PdfParseException;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PagePdfSlicer;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceRasterizer;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceStore;

// PDF 페이지 슬라이스 분할의 본체(DEV-423) — 프리뷰와 운영 생성(DEV-422)이 공유한다. 소유권·타입 검사는 호출자 몫.
// 원본은 임시 파일로 받아 파일 기반으로 파싱한다(대형 PDF 힙 억제). 슬라이스 PDF + manifest 를 S3 에 남긴다.
// 예산을 넘는 슬라이스(스캔본)는 다운샘플러가 저해상도 JPEG 페이지로 줄인다(DEV-537) — 설정으로 끌 수 있다.
// 슬라이싱 한 번(다운로드→파싱→창 직렬화→렌더→저장)은 파일 팬아웃 리미터 안에서 돈다(DEV-615) — 원본 byte[] 2벌·
// PDFBox 디코딩 이미지 캐시(PDDocument 수명)·창 버퍼가 전부 이 구간에 있어 파일 N개 동시면 힙이 N배다(2026-10-09 prod OOM).
// 전사·v4 슬라이스·프리뷰 호출자 모두 여기서 같은 문턱을 지난다. LLM 호출은 이 구간 밖이라 LLM 리미터와 중첩되지 않는다.
@Slf4j
@Service
public class PdfSlicingService {

    private final S3ContentReader contentReader;
    private final PdfSliceStore sliceStore;
    private final FileFanoutLimiter fanoutLimiter;
    private final PdfSliceRasterizer rasterizer;

    // 파라미터 이름 s3ContentReader가 BedrockConfig의 프리사인 불요 private reader 빈을 선택한다
    public PdfSlicingService(S3ContentReader s3ContentReader, PdfSliceStore sliceStore, FileFanoutLimiter fanoutLimiter,
                             @Value("${app.review.split.pdf-downsample.enabled}") boolean downsampleEnabled,
                             @Value("${app.review.split.pdf-downsample.long-edge-px}") int downsampleLongEdgePx,
                             @Value("${app.review.split.pdf-downsample.fallback-long-edge-px}") int downsampleFallbackLongEdgePx,
                             @Value("${app.review.split.pdf-downsample.jpeg-quality}") float downsampleJpegQuality) {
        this.contentReader = s3ContentReader;
        this.sliceStore = sliceStore;
        this.fanoutLimiter = fanoutLimiter;
        this.rasterizer = downsampleEnabled
                ? new PdfSliceRasterizer(downsampleLongEdgePx, downsampleFallbackLongEdgePx, downsampleJpegQuality)
                : null;
    }

    public PdfSplitPreviewResult slice(String memberId, Content content, PdfSliceParams params) {
        return fanoutLimiter.run(() -> sliceGuarded(memberId, content, params));
    }

    private PdfSplitPreviewResult sliceGuarded(String memberId, Content content, PdfSliceParams params) {
        long startNanos = System.nanoTime();
        Path tempFile = downloadToTempFile(content.getUrl());
        try (PDDocument document = load(tempFile)) {
            String previewId = UUID.randomUUID().toString();
            List<PdfSliceArtifact> slices = new PagePdfSlicer(sliceStore, rasterizer).slice(document, params, memberId, previewId);
            // 단계 경계 로그(DEV-615) — 전사·생성 로그와 content 로 짝지어 파일별 슬라이싱 소요를 읽는다
            log.info("PDF 슬라이스 완료 [content={}, pages={}, slices={}, ms={}]", content.getId(),
                    document.getNumberOfPages(), slices.size(), (System.nanoTime() - startNanos) / 1_000_000);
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
