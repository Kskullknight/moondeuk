package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

// PAGE_PDF 전략 — 페이지를 바이트 예산 그리디(또는 고정 페이지 수)로 묶어 부분 PDF를 만든다.
// 슬라이스는 확정 즉시 store로 넘기고 바이트를 해제한다(전량 메모리 보관 금지). 단독으로 예산을 넘는
// 페이지도 에러 없이 자기 혼자 슬라이스가 된다(관대 정책 — 초과 사실은 pdfByteSize로 드러난다).
// 확정 시점에 예산을 넘는 슬라이스는 rasterizer 가 있으면 저해상도 JPEG 페이지로 다운샘플해 저장한다(DEV-537) —
// 고정 페이지 모드에서도 예산(params.maxSliceBytes)을 같은 기준으로 쓴다. rasterizer 가 없으면 기존 관대 정책 그대로.
// 부분 문서는 원본 페이지를 importPage로 복사해 만들고(직접 addPage 금지 — 리소스 소유권 문제),
// temp-file 스트림 캐시를 써서 대형 문서에서 힙 사용을 줄인다.
public class PagePdfSlicer {

    private final PdfSliceStore store;
    private final PdfSliceRasterizer rasterizer;

    public PagePdfSlicer(PdfSliceStore store) {
        this(store, null);
    }

    public PagePdfSlicer(PdfSliceStore store, PdfSliceRasterizer rasterizer) {
        this.store = store;
        this.rasterizer = rasterizer;
    }

    public List<PdfSliceArtifact> slice(PDDocument source, PdfSliceParams params,
                                        String memberId, String previewId) {
        List<PdfSliceArtifact> slices = params.pagesPerSlice() != null
                ? sliceByFixedPages(source, params.pagesPerSlice(), params.overlapPages(), params.maxSliceBytes(),
                        memberId, previewId)
                : sliceByByteBudget(source, params.maxSliceBytes(), params.maxPagesPerSlice(), memberId, previewId);
        store.storeManifest(memberId, previewId, slices);
        return slices;
    }

    // 창 시작은 (pagesPerSlice − overlap) 씩 전진. 마지막 창이 이전 창에 완전히 포함되면(끝 페이지가 같으면) 만들지 않는다
    private List<PdfSliceArtifact> sliceByFixedPages(PDDocument source, int pagesPerSlice, int overlapPages,
                                                     long maxSliceBytes, String memberId, String previewId) {
        int pageCount = source.getNumberOfPages();
        int step = pagesPerSlice - overlapPages;
        List<PdfSliceArtifact> slices = new ArrayList<>();
        int previousEnd = -1;
        for (int start = 0; start < pageCount; start += step) {
            int end = Math.min(start + pagesPerSlice - 1, pageCount - 1);
            if (end <= previousEnd) {
                break;
            }
            slices.add(confirm(source, start, end, serializeRange(source, start, end), maxSliceBytes, memberId,
                    previewId, slices.size() + 1));
            previousEnd = end;
        }
        return slices;
    }

    private List<PdfSliceArtifact> sliceByByteBudget(PDDocument source, long maxSliceBytes, int maxPages,
                                                     String memberId, String previewId) {
        int pageCount = source.getNumberOfPages();
        List<PdfSliceArtifact> slices = new ArrayList<>();
        int candidateStart = -1;
        int candidateEnd = -1;
        byte[] candidateBytes = null;
        for (int page = 0; page < pageCount; page++) {
            if (candidateBytes == null) {
                // 새 후보의 첫 페이지는 단독으로 예산을 넘어도 후보로 유지한다(관대 정책)
                candidateStart = page;
                candidateEnd = page;
                candidateBytes = serializeRange(source, page, page);
                continue;
            }
            // 페이지 상한에 닿으면 직렬화 시도 없이 닫는다 — 바이트가 남아도 모델 페이지 한도가 먼저다
            boolean pageCapReached = page - candidateStart + 1 > maxPages;
            byte[] trial = pageCapReached ? null : serializeRange(source, candidateStart, page);
            if (pageCapReached || trial.length > maxSliceBytes) {
                slices.add(confirm(source, candidateStart, candidateEnd, candidateBytes, maxSliceBytes, memberId,
                        previewId, slices.size() + 1));
                // trial(기존 후보 + 이번 페이지)은 재사용할 수 없다 — 이번 페이지 단독으로 다시 직렬화한다
                candidateStart = page;
                candidateEnd = page;
                candidateBytes = serializeRange(source, page, page);
            } else {
                candidateEnd = page;
                candidateBytes = trial;
            }
        }
        if (candidateBytes != null) {
            slices.add(confirm(source, candidateStart, candidateEnd, candidateBytes, maxSliceBytes, memberId,
                    previewId, slices.size() + 1));
        }
        return slices;
    }

    // 확정 즉시 저장하고 아티팩트에는 key·크기만 남긴다 (byte[] 미보유). 예산 초과분은 저장 전에 다운샘플한다
    private PdfSliceArtifact confirm(PDDocument source, int fromIndex, int toIndex, byte[] pdfBytes,
                                     long maxSliceBytes, String memberId, String previewId, int sliceIndex) {
        if (rasterizer != null && pdfBytes.length > maxSliceBytes) {
            pdfBytes = rasterizer.rasterize(source, fromIndex, toIndex, maxSliceBytes);
        }
        String key = store.storeSlice(memberId, previewId, sliceIndex, pdfBytes);
        String previewText = extractText(source, fromIndex + 1, toIndex + 1);
        return new PdfSliceArtifact(previewText, fromIndex + 1, toIndex + 1,
                (long) pdfBytes.length, key);
    }

    private static byte[] serializeRange(PDDocument source, int fromIndex, int toIndex) {
        try (PDDocument part = new PDDocument(IOUtils.createTempFileOnlyStreamCache());
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = fromIndex; i <= toIndex; i++) {
                part.importPage(source.getPage(i));
            }
            part.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new PdfProcessingException("부분 PDF 직렬화에 실패했습니다", e);
        }
    }

    private static String extractText(PDDocument source, int startPage, int endPage) {
        try {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setStartPage(startPage);
            stripper.setEndPage(endPage);
            return stripper.getText(source).strip();
        } catch (IOException e) {
            throw new PdfProcessingException("PDF 페이지 텍스트 추출에 실패했습니다", e);
        }
    }
}
