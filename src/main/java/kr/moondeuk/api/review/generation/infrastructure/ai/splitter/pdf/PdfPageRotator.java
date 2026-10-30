package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.springframework.stereotype.Component;

// 쪽 회전 보정(DEV-629) — 원본을 다시 렌더하지 않고 쪽마다 /Rotate 에 시계 보정각을 더한다(PDF 의 /Rotate 도 시계방향).
// 화질·텍스트 레이어·파일 크기가 그대로이고, PDFRenderer·뷰어·전사 모델 모두 /Rotate 를 반영해 바로 선 쪽으로 본다.
// 보정각은 /Rotate 가 반영된 렌더(뷰어에 보이는 모습) 기준으로 판정한 값이라 기존 값에 더하면 된다.
@Component
public class PdfPageRotator {

    // 열린 문서에 바로 적용 — 운영 슬라이싱(PdfSlicingService)이 자르기 직전에 쓴다. clockwiseByPage: 1-base 쪽 → 시계 각도
    public void apply(PDDocument document, Map<Integer, Integer> clockwiseByPage) {
        clockwiseByPage.forEach((page, angle) -> {
            if (page < 1 || page > document.getNumberOfPages()) {
                throw new IllegalArgumentException("없는 쪽: " + page);
            }
            PDPage pdPage = document.getPage(page - 1);
            pdPage.setRotation(Math.floorMod(pdPage.getRotation() + angle, 360));
        });
    }

    // 바이트 → 보정 PDF 바이트 — 워크벤치 자동 보정이 결과 파일로 남길 때 쓴다
    public byte[] rotate(byte[] pdf, Map<Integer, Integer> clockwiseByPage) {
        try (PDDocument document = Loader.loadPDF(pdf); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            apply(document, clockwiseByPage);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("보정 PDF 생성에 실패했습니다", e);
        }
    }
}
