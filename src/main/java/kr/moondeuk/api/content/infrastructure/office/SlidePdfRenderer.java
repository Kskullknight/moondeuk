package kr.moondeuk.api.content.infrastructure.office;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.SourceConversionException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.poi.common.usermodel.fonts.FontInfo;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.sl.draw.DrawFontManagerDefault;
import org.apache.poi.sl.draw.Drawable;
import org.apache.poi.sl.usermodel.Slide;
import org.apache.poi.sl.usermodel.SlideShow;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

// ppt·pptx를 슬라이드 한 장 = 페이지 한 장(JPEG 이미지)인 PDF로 바꾼다(DEV-475, SlideRenderedPdf).
// 규격(장변 px·JPEG 품질)은 설정으로 고정한다 — 결과 크기가 예측 가능해야 업로드 상한 판정이 안정적이다.
// 슬라이드 하나라도 그리지 못하면 전체 실패(부분 PDF를 만들지 않는다). 텍스트 레이어는 없다.
// 폰트: 슬라이드가 요구하는 글꼴(맑은 고딕 등)이 없는 환경(컨테이너)에서는 번들한 Noto Sans KR로 대체한다 —
// Java2D의 기본 대체(Dialog)는 한글 글리프가 없어 네모로 그려지기 때문.
@Component
public class SlidePdfRenderer {

    public record RenderedPdf(byte[] bytes, int pageCount) {
    }

    private static final String BUNDLED_FONT = "/fonts/NotoSansKR-Regular.otf";

    private final int longEdgePx;
    private final float jpegQuality;
    private final Font fallbackFont;
    private final DrawFontManagerDefault fontManager;

    public SlidePdfRenderer(@Value("${app.content.slide-render.long-edge-px}") int longEdgePx,
                            @Value("${app.content.slide-render.jpeg-quality}") float jpegQuality) {
        if (longEdgePx <= 0 || jpegQuality <= 0f || jpegQuality > 1f) {
            throw new IllegalArgumentException("슬라이드 렌더링 규격이 잘못되었습니다: longEdgePx=" + longEdgePx
                    + ", jpegQuality=" + jpegQuality);
        }
        this.longEdgePx = longEdgePx;
        this.jpegQuality = jpegQuality;
        this.fallbackFont = loadBundledFont();
        this.fontManager = new FallbackFontManager(fallbackFont);
    }

    public RenderedPdf render(FileType fileType, byte[] bytes) {
        if (fileType != FileType.PPT && fileType != FileType.PPTX) {
            throw new IllegalArgumentException("슬라이드 형식이 아닙니다: " + fileType);
        }
        try (SlideShow<?, ?> show = open(fileType, bytes)) {
            List<? extends Slide<?, ?>> slides = show.getSlides();
            if (slides.isEmpty()) {
                throw new SourceConversionException(fileType, "슬라이드 없음", null);
            }
            Dimension pageSize = show.getPageSize();
            double scale = longEdgePx / Math.max(pageSize.getWidth(), pageSize.getHeight());
            int width = (int) Math.round(pageSize.getWidth() * scale);
            int height = (int) Math.round(pageSize.getHeight() * scale);
            try (PDDocument document = new PDDocument()) {
                for (Slide<?, ?> slide : slides) {
                    BufferedImage image = rasterize(slide, width, height, scale);
                    PDPage page = new PDPage(new PDRectangle((float) pageSize.getWidth(), (float) pageSize.getHeight()));
                    document.addPage(page);
                    PDImageXObject xObject = JPEGFactory.createFromImage(document, image, jpegQuality);
                    try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                        content.drawImage(xObject, 0, 0, (float) pageSize.getWidth(), (float) pageSize.getHeight());
                    }
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                document.save(out);
                return new RenderedPdf(out.toByteArray(), slides.size());
            }
        } catch (SourceConversionException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // POI는 손상·암호화·형식 불일치마다 다른 예외를 던진다 — 호출자는 "변환 불가" 한 가지로만 안내한다
            throw new SourceConversionException(fileType, "렌더링 실패", e);
        }
    }

    private static SlideShow<?, ?> open(FileType fileType, byte[] bytes) throws IOException {
        InputStream in = new ByteArrayInputStream(bytes);
        return fileType == FileType.PPTX ? new XMLSlideShow(in) : new HSLFSlideShow(in);
    }

    private BufferedImage rasterize(Slide<?, ?> slide, int width, int height, double scale) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setRenderingHint(Drawable.FONT_HANDLER, fontManager);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.scale(scale, scale);
            slide.draw(graphics);
        } finally {
            graphics.dispose();
        }
        return image;
    }

    private static Font loadBundledFont() {
        try (InputStream in = SlidePdfRenderer.class.getResourceAsStream(BUNDLED_FONT)) {
            if (in == null) {
                throw new IllegalStateException("번들 폰트가 없습니다: " + BUNDLED_FONT);
            }
            Font font = Font.createFont(Font.TRUETYPE_FONT, in);
            GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(font);
            return font;
        } catch (IOException | FontFormatException e) {
            throw new IllegalStateException("번들 폰트를 읽지 못했습니다: " + BUNDLED_FONT, e);
        }
    }

    // 요청 글꼴이 없어 AWT가 논리 폰트(Dialog 등)로 대체한 경우에만 번들 폰트로 바꾼다. 설치된 글꼴은 그대로 쓴다.
    private static final class FallbackFontManager extends DrawFontManagerDefault {

        private final Font fallback;

        FallbackFontManager(Font fallback) {
            this.fallback = fallback;
        }

        @Override
        public Font createAWTFont(Graphics2D graphics, FontInfo fontInfo, double fontSize, boolean bold, boolean italic) {
            Font font = super.createAWTFont(graphics, fontInfo, fontSize, bold, italic);
            String requested = fontInfo == null ? null : fontInfo.getTypeface();
            boolean substituted = requested == null || !requested.equalsIgnoreCase(font.getFamily());
            if (!substituted) {
                return font;
            }
            int style = (bold ? Font.BOLD : Font.PLAIN) | (italic ? Font.ITALIC : Font.PLAIN);
            return fallback.deriveFont(style, (float) fontSize);
        }
    }
}
