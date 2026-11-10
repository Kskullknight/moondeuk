package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.util.Matrix;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer.PageImage;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.ImagePlacementFinder.Placement;
import lombok.extern.slf4j.Slf4j;

// 회전 판정용 쪽 이미지를 렌더 없이 만든다 — 쪽을 JPEG 2000 스캔 한 장이 반듯하게 덮고 있을 때만.
// PDFBox 렌더는 출력이 1024px 여도 박힌 원본(예: 2192×3054 JPX)을 끝까지 풀고 ICC 변환·축소 그리기를 거쳐 0.5 vCPU 에서
// 쪽당 1.3s 가 든다(2026-11-05 prod 117쪽 759s). 여기서는 원본 코드스트림만 꺼내 낮은 해상도 단계로 디코드하고(쪽당 ~44ms),
// 쪽 /Rotate 만큼 돌려 렌더와 같은 "뷰어에 보이는 방향"으로 맞춘다. 스캔 위에 덧그린 벡터(손글씨 필기 등)는 빠진다 — 방향
// 판정에만 쓰고 전사·자르기에는 쓰지 않는다. 조건이 안 맞거나 실패하면 빈 값 → 호출측이 PDFBox 렌더로 대체한다.
@Slf4j
@Component
public class JpxPageImageSource {

    // 쪽 면적 중 이미지가 덮어야 하는 비율 — 스캔 한 장짜리 쪽만 고른다(본문 속 작은 그림은 렌더)
    static final double MIN_COVERAGE = 0.8;
    static final int MAX_REDUCE = 5;
    private static final double SKEW_TOLERANCE = 1e-3;

    private final JpxDecoder decoder;
    private final boolean enabled;

    public JpxPageImageSource(JpxDecoder decoder,
                              @Value("${app.review.generation.pdf.rotation.jpx-direct.enabled}") boolean enabled) {
        this.decoder = decoder;
        this.enabled = enabled;
    }

    // page 는 1-base. 렌더(PageImageRenderer.renderPage)와 같은 모양의 결과 — 긴 변 longEdgePx 이하, 뷰어 방향
    public Optional<PageImage> extract(PDDocument document, int page, int longEdgePx) {
        if (!enabled) {
            return Optional.empty();
        }
        try {
            PDPage pdPage = document.getPage(page - 1);
            Optional<Placement> scan = fullPageJpx(pdPage);
            if (scan.isEmpty()) {
                return Optional.empty();
            }
            COSStream stream = scan.get().image();
            byte[] jpx;
            // Flate 로 한 번 더 감싼 JPX 도 있다 — JPXDecode 앞에서 멈춰 코드스트림만 받는다
            try (InputStream in = new PDStream(stream).createInputStream(List.of(COSName.JPX_DECODE.getName()))) {
                jpx = in.readAllBytes();
            }
            int longEdge = Math.max(stream.getInt(COSName.WIDTH), stream.getInt(COSName.HEIGHT));
            Optional<BufferedImage> decoded = decoder.decode(jpx, reduceLevel(longEdge, longEdgePx));
            if (decoded.isEmpty()) {
                return Optional.empty();
            }
            int pdfRotate = Math.floorMod(pdPage.getRotation(), 360);
            BufferedImage image = PageImageRenderer.rotateClockwise(scaleToLongEdge(decoded.get(), longEdgePx), pdfRotate);
            return Optional.of(new PageImage(page, pdfRotate, image.getWidth(), image.getHeight(),
                    PageImageRenderer.toJpeg(image)));
        } catch (IOException | RuntimeException e) {
            log.debug("JPX 직접 추출 실패, 렌더로 대체 [page={}]: {}", page, e.toString());
            return Optional.empty();
        }
    }

    // 결과 긴 변이 목표의 절반 이상으로 남는 가장 깊은 단계 — 3054px·목표 1024 → 2(763px)
    static int reduceLevel(int imageLongEdge, int targetLongEdge) {
        int level = 0;
        while (level < MAX_REDUCE && (imageLongEdge >> (level + 1)) >= targetLongEdge / 2) {
            level++;
        }
        return level;
    }

    // 쪽에서 가장 크게 그려진 이미지가 JPX 이고, 회전·기울임 없이 똑바로 놓여(a>0, d>0, b=c=0) 쪽의 MIN_COVERAGE 이상을 덮을 때
    static Optional<Placement> fullPageJpx(PDPage page) throws IOException {
        Placement largest = null;
        double largestArea = 0;
        for (Placement placement : ImagePlacementFinder.find(page)) {
            Matrix m = placement.ctm();
            double area = Math.abs(m.getValue(0, 0) * m.getValue(1, 1) - m.getValue(0, 1) * m.getValue(1, 0));
            if (area > largestArea) {
                largest = placement;
                largestArea = area;
            }
        }
        if (largest == null || !isJpx(largest.image()) || largest.image().getBoolean(COSName.IMAGE_MASK, false)) {
            return Optional.empty();
        }
        Matrix m = largest.ctm();
        double a = m.getValue(0, 0);
        double b = m.getValue(0, 1);
        double c = m.getValue(1, 0);
        double d = m.getValue(1, 1);
        double scale = Math.max(Math.abs(a), Math.abs(d));
        if (a <= 0 || d <= 0 || Math.abs(b) > SKEW_TOLERANCE * scale || Math.abs(c) > SKEW_TOLERANCE * scale) {
            return Optional.empty();
        }
        PDRectangle box = page.getCropBox();
        double pageArea = (double) box.getWidth() * box.getHeight();
        return pageArea > 0 && a * d / pageArea >= MIN_COVERAGE ? Optional.of(largest) : Optional.empty();
    }

    private static boolean isJpx(COSStream stream) {
        COSBase filters = stream.getDictionaryObject(COSName.FILTER);
        List<COSName> names = new ArrayList<>();
        if (filters instanceof COSName name) {
            names.add(name);
        } else if (filters instanceof COSArray array) {
            for (COSBase item : array) {
                if (item instanceof COSName name) {
                    names.add(name);
                }
            }
        }
        return !names.isEmpty() && COSName.JPX_DECODE.equals(names.get(names.size() - 1));
    }

    private static BufferedImage scaleToLongEdge(BufferedImage source, int longEdgePx) {
        double scale = (double) longEdgePx / Math.max(source.getWidth(), source.getHeight());
        if (scale >= 1.0 && source.getType() == BufferedImage.TYPE_INT_RGB) {
            return source;
        }
        double applied = Math.min(1.0, scale);
        int width = Math.max(1, (int) Math.round(source.getWidth() * applied));
        int height = Math.max(1, (int) Math.round(source.getHeight() * applied));
        BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return scaled;
    }
}
