package kr.moondeuk.api.review.generation.application;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.SourceConversionException;
import kr.moondeuk.api.content.infrastructure.office.OfficePdfRenderer;
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.application.rotation.PageRotation;
import kr.moondeuk.api.review.generation.application.rotation.PageRotationDetector;
import kr.moondeuk.api.review.generation.application.rotation.RotationSamplePlan;
import kr.moondeuk.api.review.generation.exception.PdfParseException;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.JpxPageImageSource;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer.PageImage;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PagePdfSlicer;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfPageRotator;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceRasterizer;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceStore;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.TextLayerOrientation;

// PDF 페이지 슬라이스 분할의 본체(DEV-423) — 프리뷰와 운영 생성(DEV-422)이 공유한다. 소유권·타입 검사는 호출자 몫.
// 원본은 임시 파일로 받아 파일 기반으로 파싱한다(대형 PDF 힙 억제). 슬라이스 PDF + manifest 를 S3 에 남긴다.
// 예산을 넘는 슬라이스(스캔본)는 다운샘플러가 저해상도 JPEG 페이지로 줄인다(DEV-537) — 설정으로 끌 수 있다.
// 슬라이싱 한 번(다운로드→파싱→창 직렬화→렌더→저장)은 파일 팬아웃 리미터 안에서 돈다(DEV-615) — 원본 byte[] 2벌·
// PDFBox 디코딩 이미지 캐시(PDDocument 수명)·창 버퍼가 전부 이 구간에 있어 파일 N개 동시면 힙이 N배다(2026-10-09 prod OOM).
// 전사·v4 슬라이스·프리뷰 호출자 모두 여기서 같은 문턱을 지난다. LLM 호출은 이 구간 밖이라 LLM 리미터와 중첩되지 않는다.
// 쪽 회전 보정(DEV-629, pdf.rotation.enabled): 자르기 직전에 표본 쪽의 방향을 판정하고, 정방향이 아니면 전체를 판정해 누운 쪽의 /Rotate 를 고친다 — 슬라이스·다운샘플·
// 전사 모델이 모두 바로 선 쪽을 본다. 리미터 구간을 ① 다운로드 ② 쪽 렌더 ③ 열기·회전·자르기로 나누고, 판정 호출은 ②에서 쪽마다
// 비동기로 출발시켜 리미터 밖에서 돈다(동시 1 퍼밋을 쥔 채 LLM 응답을 기다리면 다른 잡의 슬라이싱이 멈춘다). 구간 사이는 임시 파일로 잇는다.
// 글자 레이어가 있는 쪽은 렌더·LLM 없이 글자 방향으로 정한다(DEV-701) — 판정은 스캔·이미지 쪽만.
// PPT·PPTX(서버가 렌더한 PDF)는 판정하지 않고, 렌더·판정 실패는 원본 그대로 자른다(fail-open). 원본 S3 객체는 건드리지 않는다.
// DOC·DOCX(단계 생성 경로, DEV-627)는 다운로드 구간에서 LibreOffice 로 PDF 를 렌더해 자른다 — soffice 프로세스(피크 ~700MB)가
// 파일 팬아웃 상한을 넘어 겹치지 않게 같은 퍼밋 안에서 돈다. 렌더한 PDF 도 회전 판정은 하지 않는다(PPT 와 같음).
@Slf4j
@Service
public class PdfSlicingService {

    private final S3ContentReader contentReader;
    private final PdfSliceStore sliceStore;
    private final FileFanoutLimiter fanoutLimiter;
    private final PdfSliceRasterizer rasterizer;
    // 셋 다 null 이면 회전 보정 없음(테스트 조립)
    private final PageRotationDetector rotationDetector;
    private final PageImageRenderer pageRenderer;
    private final PdfPageRotator rotator;
    // null 이면 판정 이미지를 늘 렌더한다 — 있으면 JPEG 2000 스캔 쪽은 렌더 없이 낮은 해상도로 직접 디코드(2026-11-05)
    private final JpxPageImageSource directSource;
    // null 이면 오피스 문서 렌더 없음(테스트 조립) — DOC·DOCX 가 오면 IllegalStateException
    private final OfficePdfRenderer officeRenderer;

    // 파라미터 이름 s3ContentReader가 BedrockConfig의 프리사인 불요 private reader 빈을 선택한다
    @Autowired
    public PdfSlicingService(S3ContentReader s3ContentReader, PdfSliceStore sliceStore, FileFanoutLimiter fanoutLimiter,
                             PageRotationDetector rotationDetector, PageImageRenderer pageRenderer,
                             JpxPageImageSource directSource,
                             PdfPageRotator rotator,
                             OfficePdfRenderer officeRenderer,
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
        this.rotationDetector = rotationDetector;
        this.pageRenderer = pageRenderer;
        this.directSource = directSource;
        this.rotator = rotator;
        this.officeRenderer = officeRenderer;
    }

    // 직접 디코드 없이 늘 렌더하는 조립 — 테스트용
    public PdfSlicingService(S3ContentReader s3ContentReader, PdfSliceStore sliceStore, FileFanoutLimiter fanoutLimiter,
                             PageRotationDetector rotationDetector, PageImageRenderer pageRenderer,
                             PdfPageRotator rotator, OfficePdfRenderer officeRenderer,
                             boolean downsampleEnabled, int downsampleLongEdgePx, int downsampleFallbackLongEdgePx,
                             float downsampleJpegQuality) {
        this(s3ContentReader, sliceStore, fanoutLimiter, rotationDetector, pageRenderer, null, rotator, officeRenderer,
                downsampleEnabled, downsampleLongEdgePx, downsampleFallbackLongEdgePx, downsampleJpegQuality);
    }

    // 회전 보정 없는 조립 — 단위 테스트용
    public PdfSlicingService(S3ContentReader s3ContentReader, PdfSliceStore sliceStore, FileFanoutLimiter fanoutLimiter,
                             boolean downsampleEnabled, int downsampleLongEdgePx, int downsampleFallbackLongEdgePx,
                             float downsampleJpegQuality) {
        this(s3ContentReader, sliceStore, fanoutLimiter, null, null, null, null, downsampleEnabled, downsampleLongEdgePx,
                downsampleFallbackLongEdgePx, downsampleJpegQuality);
    }

    // 내려받은(doc·docx 는 렌더한) PDF 임시 파일과 쪽 회전 판정 결과 — 같은 문서를 여러 단위로 자를 때
    // 다운로드·렌더·회전 판정을 한 번만 하려고 들고 다닌다. close 가 임시 파일을 지운다
    public static class PreparedPdf implements AutoCloseable {

        private final Path file;
        private final Map<Integer, Integer> rotations;

        PreparedPdf(Path file, Map<Integer, Integer> rotations) {
            this.file = file;
            this.rotations = rotations;
        }

        @Override
        public void close() {
            deleteQuietly(file);
        }
    }

    public PdfSplitPreviewResult slice(String memberId, Content content, PdfSliceParams params) {
        try (PreparedPdf prepared = prepare(content)) {
            return slice(memberId, content, prepared, params);
        }
    }

    public PreparedPdf prepare(Content content) {
        long downloadStart = System.nanoTime();
        Path tempFile = fanoutLimiter.run(() -> downloadToTempFile(content));
        log.debug("PDF 다운로드 [content={}, ms={}]", content.getId(), (System.nanoTime() - downloadStart) / 1_000_000);
        try {
            return new PreparedPdf(tempFile, detectRotations(content, tempFile));
        } catch (RuntimeException e) {
            deleteQuietly(tempFile);
            throw e;
        }
    }

    public PdfSplitPreviewResult slice(String memberId, Content content, PreparedPdf prepared, PdfSliceParams params) {
        return slice(memberId, content, prepared, params, slice -> {
        });
    }

    // 창을 저장하는 대로 onSlice 로 넘긴다(DEV-702 큐 경로) — 팬아웃 퍼밋 안에서 불리므로 짧게(행 삽입·메시지 발행) 끝낼 것
    public PdfSplitPreviewResult slice(String memberId, Content content, PreparedPdf prepared, PdfSliceParams params,
                                       Consumer<PdfSliceArtifact> onSlice) {
        return fanoutLimiter.run(() -> sliceGuarded(memberId, content, params, prepared.file, prepared.rotations,
                onSlice));
    }

    // 누운 쪽 → 시계 보정각. 쪽 렌더는 리미터 안, 판정 호출은 밖 — 쪽을 렌더하는 대로 판정을 출발시켜 렌더와 판정을 겹치고, 렌더가
    // 끝나면 퍼밋을 놓고 판정을 기다린다. 표본(RotationSamplePlan)을 먼저 판정해 전부 정방향이면 나머지 쪽은 렌더하지 않는다 — 무거운
    // 스캔본은 쪽당 렌더가 수 초라 전체 렌더가 동시 1 퍼밋을 오래 쥐어 뒤 잡이 줄 선다(2026-11-05 prod, 117쪽 759초). 표본에 정방향이
    // 아닌 쪽이 하나라도 있으면 나머지도 판정한다. 꺼져 있거나 PDF 가 아니거나 렌더·판정이 실패하면 빈 맵(원본 그대로).
    // 글자 레이어 쪽(DEV-701)은 글자 방향으로 바로 정하고 렌더·판정·표본에서 뺀다 — 표본과 나머지는 글자로 못 정한 쪽 사이에서만.
    // 나머지 쪽 렌더가 실패하면 글자로 정한 보정만 쓴다(표본 렌더 실패는 지금처럼 원본 그대로).
    // 열 수 없는 PDF 는 여기서 넘기지 않는다 — 자르기 단계가 기존과 같은 PdfParseException 을 낸다
    private Map<Integer, Integer> detectRotations(Content content, Path tempFile) {
        if (rotationDetector == null || !rotationDetector.properties().enabled()
                || content.getFileType() != FileType.PDF) {
            return Map.of();
        }
        SampleRender sample;
        long startNanos = System.nanoTime();
        PageRotationDetector.Settings settings = rotationDetector.defaultSettings();
        try {
            sample = fanoutLimiter.run(() -> renderSample(content, tempFile, settings));
        } catch (PdfParseException e) {
            return Map.of();
        } catch (RuntimeException e) {
            log.warn("쪽 회전 판정 실패, 원본 그대로 자른다 [content={}]", content.getId(), e);
            return Map.of();
        }
        Map<Integer, Integer> rotations = new LinkedHashMap<>(sample.textRotations());
        if (sample.candidates().isEmpty()) {
            log.info("쪽 회전 판정 생략 [content={}, reason=text-layer, pages={}, textRotated={}]", content.getId(),
                    sample.pageCount(), rotations);
            return rotations;
        }
        try {
            rotations.putAll(judgeImages(content, tempFile, settings, sample, startNanos));
        } catch (RuntimeException e) {
            log.warn("쪽 회전 판정 실패, 글자 레이어 보정만 적용한다 [content={}]", content.getId(), e);
        }
        return rotations;
    }

    // 글자로 못 정한 쪽의 이미지 판정 — 표본을 기다리고, 정방향이 아닌 쪽이 있으면 나머지도 렌더·판정한다
    private Map<Integer, Integer> judgeImages(Content content, Path tempFile, PageRotationDetector.Settings settings,
                                              SampleRender sample, long startNanos) {
        List<PageRotation> rotations =
                new ArrayList<>(rotationDetector.await(content.getId(), sample.pending(), startNanos));
        List<Integer> remaining = sample.remainingPages();
        if (remaining.isEmpty()) {
            return PageRotationDetector.rotatedPages(rotations);
        }
        if (rotations.stream().allMatch(PageRotation::upright)) {
            log.info("쪽 회전 판정 생략 [content={}, pages={}, textLayer={}, judged={}, skipped={}]", content.getId(),
                    sample.pageCount(), sample.pageCount() - sample.candidates().size(), rotations.size(),
                    remaining.size());
            return Map.of();
        }
        long restStartNanos = System.nanoTime();
        List<CompletableFuture<PageRotation>> rest =
                fanoutLimiter.run(() -> renderRemaining(tempFile, remaining, settings));
        rotations.addAll(rotationDetector.await(content.getId(), rest, restStartNanos));
        return PageRotationDetector.rotatedPages(rotations);
    }

    // 표본 렌더 결과 — 판정 대기는 퍼밋 밖에서 하므로 문서를 닫고 들고 나온다. candidates 는 글자로 못 정해 이미지로 판정할 쪽
    private record SampleRender(int pageCount, Map<Integer, Integer> textRotations, List<Integer> candidates,
                                List<Integer> sampledPages, List<CompletableFuture<PageRotation>> pending) {

        List<Integer> remainingPages() {
            return candidates.stream().filter(page -> !sampledPages.contains(page)).toList();
        }
    }

    private SampleRender renderSample(Content content, Path tempFile, PageRotationDetector.Settings settings) {
        try (PDDocument document = load(tempFile)) {
            Map<Integer, Integer> text = textLayerOrientation(content, document);
            Map<Integer, Integer> textRotations = new LinkedHashMap<>();
            text.forEach((page, angle) -> {
                if (angle != 0) {
                    textRotations.put(page, angle);
                }
            });
            List<Integer> candidates = IntStream.rangeClosed(1, document.getNumberOfPages())
                    .filter(page -> !text.containsKey(page)).boxed().toList();
            if (candidates.isEmpty()) {
                return new SampleRender(document.getNumberOfPages(), textRotations, candidates, List.of(), List.of());
            }
            List<Boolean> landscape = candidates.stream().map(page -> isLandscape(document.getPage(page - 1))).toList();
            // 표본은 후보 순번(1-base)으로 나온다 — 실제 쪽 번호로 돌린다
            List<Integer> sampled = RotationSamplePlan.of(landscape, rotationDetector.properties().samplePages())
                    .pages().stream().map(index -> candidates.get(index - 1)).toList();
            return new SampleRender(document.getNumberOfPages(), textRotations, candidates, sampled,
                    renderAndSubmit(document, sampled, settings));
        } catch (IOException e) {
            throw new PdfProcessingException("PDF 문서를 닫는 중 실패했습니다", e);
        }
    }

    // 글자 레이어를 못 읽으면 모든 쪽을 이미지 판정으로 넘긴다(지금까지와 같은 동작)
    private static Map<Integer, Integer> textLayerOrientation(Content content, PDDocument document) {
        try {
            return TextLayerOrientation.read(document);
        } catch (RuntimeException e) {
            log.warn("PDF 글자 레이어를 읽지 못해 모든 쪽을 이미지로 판정한다 [content={}]", content.getId(), e);
            return Map.of();
        }
    }

    private List<CompletableFuture<PageRotation>> renderRemaining(Path tempFile, List<Integer> pages,
                                                                  PageRotationDetector.Settings settings) {
        try (PDDocument document = load(tempFile)) {
            return renderAndSubmit(document, pages, settings);
        } catch (IOException e) {
            throw new PdfProcessingException("PDF 문서를 닫는 중 실패했습니다", e);
        }
    }

    private List<CompletableFuture<PageRotation>> renderAndSubmit(PDDocument document, List<Integer> pages,
                                                                  PageRotationDetector.Settings settings) {
        long startNanos = System.nanoTime();
        int longEdgePx = rotationDetector.properties().longEdgePx();
        PDFRenderer renderer = pageRenderer.renderer(document);
        List<CompletableFuture<PageRotation>> pending = new ArrayList<>();
        int direct = 0;
        for (int page : pages) {
            Optional<PageImage> decoded = directSource == null
                    ? Optional.empty() : directSource.extract(document, page, longEdgePx);
            if (decoded.isPresent()) {
                direct++;
            }
            PageImage image = decoded.orElseGet(() -> pageRenderer.renderPage(renderer, document, page, longEdgePx));
            pending.add(rotationDetector.submit(image, settings));
        }
        // direct = 렌더 없이 JPX 를 직접 디코드한 쪽 수(나머지는 PDFBox 렌더)
        log.info("쪽 회전 판정용 렌더 [pages={}, direct={}, ms={}]", pending.size(), direct,
                (System.nanoTime() - startNanos) / 1_000_000);
        return pending;
    }

    // 뷰어에 보이는 모양 — /Rotate 90·270 이면 CropBox 의 가로·세로가 바뀌어 보인다
    private static boolean isLandscape(PDPage page) {
        PDRectangle box = page.getCropBox();
        int rotation = Math.floorMod(page.getRotation(), 360);
        boolean swapped = rotation == 90 || rotation == 270;
        return swapped ? box.getHeight() > box.getWidth() : box.getWidth() > box.getHeight();
    }

    private PdfSplitPreviewResult sliceGuarded(String memberId, Content content, PdfSliceParams params, Path tempFile,
                                               Map<Integer, Integer> rotations,
                                               Consumer<PdfSliceArtifact> onSlice) {
        long startNanos = System.nanoTime();
        try (PDDocument document = load(tempFile)) {
            if (!rotations.isEmpty()) {
                rotator.apply(document, rotations);
            }
            String previewId = UUID.randomUUID().toString();
            List<PdfSliceArtifact> slices = new PagePdfSlicer(sliceStore, rasterizer).slice(document, params, memberId,
                    previewId, onSlice);
            // 단계 경계 로그(DEV-615) — 전사·생성 로그와 content 로 짝지어 파일별 슬라이싱 소요를 읽는다
            log.info("PDF 슬라이스 완료 [content={}, pages={}, slices={}, ms={}]", content.getId(),
                    document.getNumberOfPages(), slices.size(), (System.nanoTime() - startNanos) / 1_000_000);
            return new PdfSplitPreviewResult(previewId, slices);
        } catch (IOException e) {
            throw new PdfProcessingException("PDF 문서를 닫는 중 실패했습니다", e);
        }
    }

    private Path downloadToTempFile(Content content) {
        try {
            Path tempFile = Files.createTempFile("pdf-slice-", ".pdf");
            try {
                Files.write(tempFile, pdfBytesOf(content));
                return tempFile;
            } catch (RuntimeException e) {
                deleteQuietly(tempFile);
                throw e;
            }
        } catch (IOException e) {
            throw new UncheckedIOException("PDF 임시 파일 생성에 실패했습니다", e);
        }
    }

    // PDF·PPT 계열(저장 형식이 이미 PDF)은 원본 그대로, DOC·DOCX 는 렌더한 PDF
    private byte[] pdfBytesOf(Content content) {
        byte[] original = contentReader.download(content.getUrl());
        FileType fileType = content.getFileType();
        if (fileType != FileType.DOC && fileType != FileType.DOCX) {
            return original;
        }
        if (officeRenderer == null) {
            throw new IllegalStateException("오피스 문서 렌더러 없이 조립되어 " + fileType + " 를 자를 수 없습니다");
        }
        long startNanos = System.nanoTime();
        OfficePdfRenderer.RenderedPdf rendered;
        try {
            rendered = officeRenderer.render(fileType, original);
        } catch (SourceConversionException e) {
            // 렌더 사유(soffice 종료 코드·로그 꼬리)는 잡 errorMessage 로 앱에 내려가므로 사용자용 문구로 바꾸고 원인은 cause 로 남긴다
            throw new PdfParseException("문서를 열 수 없습니다 (손상되었거나 암호로 보호된 파일)", e);
        }
        log.info("오피스 문서 PDF 렌더 [content={}, type={}, pages={}, ms={}]", content.getId(), fileType,
                rendered.pageCount(), (System.nanoTime() - startNanos) / 1_000_000);
        return rendered.bytes();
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
