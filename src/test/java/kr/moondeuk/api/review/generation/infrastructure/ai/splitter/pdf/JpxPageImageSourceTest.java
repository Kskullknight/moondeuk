package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer.PageImage;

// 회전 판정 이미지 직접 디코드 — 쪽을 반듯한 JPX 한 장이 덮을 때만 디코더를 부르고, 나머지는 빈 값(렌더로 대체)
class JpxPageImageSourceTest {

    // JP2 상자 서명 + 임의 바이트 — 가짜 디코더만 쓰므로 실제 코드스트림일 필요는 없다
    private static final byte[] JP2 = {0, 0, 0, 0x0C, 0x6A, 0x50, 0x20, 0x20, 1, 2, 3, 4};
    private static final float PAGE_W = 612;
    private static final float PAGE_H = 852;

    private static final class RecordingDecoder implements JpxDecoder {
        final List<byte[]> inputs = new ArrayList<>();
        final List<Integer> reduces = new ArrayList<>();
        Optional<BufferedImage> result;

        RecordingDecoder(int width, int height) {
            result = Optional.of(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB));
        }

        @Override
        public Optional<BufferedImage> decode(byte[] jpx, int reduce) {
            inputs.add(jpx);
            reduces.add(reduce);
            return result;
        }
    }

    // 이미지 XObject 하나를 cm a b c d e f 로 그리는 쪽 1장짜리 문서
    private static PDDocument document(List<COSName> filters, byte[] data, int imageW, int imageH,
                                       String cm, int pageRotate) throws IOException {
        PDDocument document = new PDDocument();
        PDPage page = new PDPage(new PDRectangle(PAGE_W, PAGE_H));
        page.setRotation(pageRotate);
        COSStream image = document.getDocument().createCOSStream();
        image.setItem(COSName.TYPE, COSName.XOBJECT);
        image.setItem(COSName.SUBTYPE, COSName.IMAGE);
        image.setInt(COSName.WIDTH, imageW);
        image.setInt(COSName.HEIGHT, imageH);
        image.setInt(COSName.BITS_PER_COMPONENT, 8);
        image.setItem(COSName.COLORSPACE, COSName.DEVICERGB);
        if (filters.size() == 1) {
            image.setItem(COSName.FILTER, filters.get(0));
        } else {
            COSArray array = new COSArray();
            filters.forEach(array::add);
            image.setItem(COSName.FILTER, array);
        }
        try (OutputStream out = image.createRawOutputStream()) {
            out.write(data);
        }
        COSDictionary xObjects = new COSDictionary();
        xObjects.setItem(COSName.getPDFName("Im0"), image);
        PDResources resources = new PDResources();
        resources.getCOSObject().setItem(COSName.XOBJECT, xObjects);
        page.setResources(resources);
        PDStream contents = new PDStream(document);
        try (OutputStream out = contents.createOutputStream()) {
            out.write(("q " + cm + " cm /Im0 Do Q").getBytes(StandardCharsets.US_ASCII));
        }
        page.setContents(contents);
        document.addPage(page);
        return document;
    }

    private static String fullPage() {
        return PAGE_W + " 0 0 " + PAGE_H + " 0 0";
    }

    private static Optional<PageImage> extract(RecordingDecoder decoder, PDDocument document) {
        return new JpxPageImageSource(decoder, true).extract(document, 1, 1024);
    }

    @Nested
    class 직접_디코드 {

        @Test
        void 쪽을_덮는_JPX_는_코드스트림을_낮은_해상도_단계로_디코드한다() throws IOException {
            // given — 2192×3054 스캔, 목표 1024 → 단계 2(1/4)
            RecordingDecoder decoder = new RecordingDecoder(548, 764);
            try (PDDocument document = document(List.of(COSName.JPX_DECODE), JP2, 2192, 3054, fullPage(), 0)) {

                // when
                Optional<PageImage> image = extract(decoder, document);

                // then
                assertThat(decoder.reduces).containsExactly(2);
                assertThat(decoder.inputs.get(0)).isEqualTo(JP2);
                assertThat(image).hasValueSatisfying(i -> {
                    assertThat(i.page()).isEqualTo(1);
                    assertThat(i.pdfRotate()).isZero();
                    assertThat(i.width()).isEqualTo(548);
                    assertThat(i.height()).isEqualTo(764);
                    assertThat(i.jpeg()).isNotEmpty();
                });
            }
        }

        @Test
        void 쪽_회전값만큼_돌려_렌더와_같은_방향으로_맞춘다() throws IOException {
            // given — 가로로 저장된 스캔을 /Rotate 270 으로 세워 보여 주는 쪽(세계사 필기노트 실사례)
            RecordingDecoder decoder = new RecordingDecoder(585, 414);
            try (PDDocument document = document(List.of(COSName.JPX_DECODE), JP2, 2339, 1654, fullPage(), 270)) {

                // when
                Optional<PageImage> image = extract(decoder, document);

                // then
                assertThat(image).hasValueSatisfying(i -> {
                    assertThat(i.pdfRotate()).isEqualTo(270);
                    assertThat(i.width()).isEqualTo(414);
                    assertThat(i.height()).isEqualTo(585);
                });
            }
        }

        @Test
        void Flate_로_감싼_JPX_는_겉_필터만_풀어_코드스트림을_넘긴다() throws IOException {
            // given
            ByteArrayOutputStream deflated = new ByteArrayOutputStream();
            try (DeflaterOutputStream out = new DeflaterOutputStream(deflated, new Deflater())) {
                out.write(JP2);
            }
            RecordingDecoder decoder = new RecordingDecoder(548, 764);
            try (PDDocument document = document(List.of(COSName.FLATE_DECODE, COSName.JPX_DECODE),
                    deflated.toByteArray(), 2192, 3054, fullPage(), 0)) {

                // when
                Optional<PageImage> image = extract(decoder, document);

                // then
                assertThat(image).isPresent();
                assertThat(decoder.inputs.get(0)).isEqualTo(JP2);
            }
        }

        @Test
        void 목표보다_큰_디코드_결과는_긴_변을_목표로_줄인다() throws IOException {
            // given — 디코더가 단계를 덜 줄여 돌려준 경우
            RecordingDecoder decoder = new RecordingDecoder(1096, 1527);
            try (PDDocument document = document(List.of(COSName.JPX_DECODE), JP2, 2192, 3054, fullPage(), 0)) {

                // when
                Optional<PageImage> image = extract(decoder, document);

                // then
                assertThat(image).hasValueSatisfying(i -> assertThat(Math.max(i.width(), i.height())).isEqualTo(1024));
            }
        }
    }

    @Nested
    class 렌더로_대체 {

        @Test
        void 쪽의_일부만_덮는_이미지는_디코드하지_않는다() throws IOException {
            RecordingDecoder decoder = new RecordingDecoder(548, 764);
            try (PDDocument document = document(List.of(COSName.JPX_DECODE), JP2, 2192, 3054,
                    (PAGE_W / 2) + " 0 0 " + PAGE_H + " 0 0", 0)) {

                assertThat(extract(decoder, document)).isEmpty();
                assertThat(decoder.inputs).isEmpty();
            }
        }

        @Test
        void 돌려서_배치한_이미지는_디코드하지_않는다() throws IOException {
            // given — 90° 회전 배치(cm 0 h -w 0 w 0)
            RecordingDecoder decoder = new RecordingDecoder(548, 764);
            try (PDDocument document = document(List.of(COSName.JPX_DECODE), JP2, 2192, 3054,
                    "0 " + PAGE_H + " -" + PAGE_W + " 0 " + PAGE_W + " 0", 0)) {

                assertThat(extract(decoder, document)).isEmpty();
                assertThat(decoder.inputs).isEmpty();
            }
        }

        @Test
        void JPEG_이미지는_디코드하지_않는다() throws IOException {
            RecordingDecoder decoder = new RecordingDecoder(548, 764);
            try (PDDocument document = document(List.of(COSName.DCT_DECODE), JP2, 2192, 3054, fullPage(), 0)) {

                assertThat(extract(decoder, document)).isEmpty();
                assertThat(decoder.inputs).isEmpty();
            }
        }

        @Test
        void 꺼져_있으면_디코더를_부르지_않는다() throws IOException {
            RecordingDecoder decoder = new RecordingDecoder(548, 764);
            try (PDDocument document = document(List.of(COSName.JPX_DECODE), JP2, 2192, 3054, fullPage(), 0)) {

                assertThat(new JpxPageImageSource(decoder, false).extract(document, 1, 1024)).isEmpty();
                assertThat(decoder.inputs).isEmpty();
            }
        }

        @Test
        void 디코더가_실패하면_빈_값이다() throws IOException {
            RecordingDecoder decoder = new RecordingDecoder(548, 764);
            decoder.result = Optional.empty();
            try (PDDocument document = document(List.of(COSName.JPX_DECODE), JP2, 2192, 3054, fullPage(), 0)) {

                assertThat(extract(decoder, document)).isEmpty();
            }
        }
    }

    @Test
    void 해상도_단계는_결과_긴_변이_목표의_절반_이상으로_남는_가장_깊은_단계다() {
        assertThat(JpxPageImageSource.reduceLevel(3054, 1024)).isEqualTo(2);
        assertThat(JpxPageImageSource.reduceLevel(2339, 1024)).isEqualTo(2);
        assertThat(JpxPageImageSource.reduceLevel(1500, 1024)).isEqualTo(1);
        assertThat(JpxPageImageSource.reduceLevel(800, 1024)).isZero();
        assertThat(JpxPageImageSource.reduceLevel(100_000, 1024)).isEqualTo(JpxPageImageSource.MAX_REDUCE);
    }
}
