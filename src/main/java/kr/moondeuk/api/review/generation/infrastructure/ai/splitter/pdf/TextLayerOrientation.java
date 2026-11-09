package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;

// 글자 레이어로 쪽 방향 정하기(DEV-701) — 회전 판정(DEV-629)의 렌더·LLM 호출은 스캔·이미지 쪽에만 필요하다. 글자가 보이는 쪽은
// 글자 방향만으로 시계 보정각을 바로 낸다(2026-11-09 dev, 글자 레이어 224쪽 PDF 의 전 쪽 판정이 179초·입력 토큰 22.5만).
// - 보이는 글자만 센다: CropBox 밖(인쇄 슬러그 — 수능특강 PDF 는 쪽마다 90·180·270° 작업 표기 수백 자)과 투명 글자(스캔 OCR 레이어)는 뺀다.
//   OCR 레이어는 회전된 스캔에도 정방향으로 얹힐 수 있어 이미지 판정에 맡긴다 — 스캔·손글씨 PDF 판정은 지금과 같다.
// - 보이는 글자가 MIN_VISIBLE_CHARS 이상이고 한 방향이 MIN_DOMINANT_SHARE 이상인 쪽만 정한다. 나머지 쪽은 결과에 없다(이미지 판정 대상).
// - PDFBox 글자 방향(getDir)은 /Rotate 를 무시한 사용자 공간 반시계 각이라 뷰어에 보이는 방향은 dir − /Rotate 다. 이를 0 으로 만드는
//   시계 보정각 (dir − /Rotate) mod 360 을 낸다 — PdfPageRotator 가 /Rotate 에 더하는 값과 같은 규약.
// 224쪽 추출 ≈ 1초(로컬). 이미 연 문서를 받는다 — 호출자는 회전 판정 렌더와 같은 팬아웃 퍼밋 안에서 부른다.
public final class TextLayerOrientation {

    static final int MIN_VISIBLE_CHARS = 50;
    static final double MIN_DOMINANT_SHARE = 0.9;

    private TextLayerOrientation() {
    }

    // 1-base 쪽 → 시계 보정각(0 = 정방향). 글자 레이어로 정하지 못한 쪽은 빠진다. 쪽 번호 오름차순
    public static Map<Integer, Integer> read(PDDocument document) {
        Map<Integer, Map<Integer, Integer>> charsByPage = new HashMap<>();
        PDFTextStripper stripper = new PDFTextStripper() {
            @Override
            protected void processTextPosition(TextPosition text) {
                if (visible(text, getGraphicsState().getTextState().getRenderingMode())) {
                    charsByPage.computeIfAbsent(getCurrentPageNo(), page -> new HashMap<>())
                            .merge(Math.floorMod(Math.round(text.getDir()), 360), 1, Integer::sum);
                }
            }
        };
        try {
            stripper.writeText(document, Writer.nullWriter());
        } catch (IOException e) {
            throw new UncheckedIOException("PDF 글자 레이어를 읽지 못했습니다", e);
        }
        Map<Integer, Integer> corrections = new TreeMap<>();
        charsByPage.forEach((page, byDir) -> dominantDir(byDir).ifPresent(dir -> corrections.put(page,
                Math.floorMod(dir - document.getPage(page - 1).getRotation(), 360))));
        return corrections;
    }

    // 글자 행렬 이동값은 /Rotate 와 무관하게 CropBox 왼쪽 아래 기준 — 0~쪽 너비·높이 안이면 보인다
    private static boolean visible(TextPosition text, RenderingMode mode) {
        if (mode == RenderingMode.NEITHER || mode == RenderingMode.NEITHER_CLIP || text.getUnicode().isBlank()) {
            return false;
        }
        Matrix matrix = text.getTextMatrix();
        float x = matrix.getTranslateX();
        float y = matrix.getTranslateY();
        return x >= 0 && y >= 0 && x <= text.getPageWidth() && y <= text.getPageHeight();
    }

    // PDFBox getDir 는 0·90·180·270 중 하나다
    private static Optional<Integer> dominantDir(Map<Integer, Integer> byDir) {
        int total = byDir.values().stream().mapToInt(Integer::intValue).sum();
        if (total < MIN_VISIBLE_CHARS) {
            return Optional.empty();
        }
        return byDir.entrySet().stream()
                .filter(entry -> entry.getValue() >= total * MIN_DOMINANT_SHARE)
                .map(Map.Entry::getKey)
                .findFirst();
    }
}
