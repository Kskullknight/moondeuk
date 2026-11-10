package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.apache.pdfbox.contentstream.PDFStreamEngine;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.contentstream.operator.OperatorProcessor;
import org.apache.pdfbox.contentstream.operator.state.Concatenate;
import org.apache.pdfbox.contentstream.operator.state.Restore;
import org.apache.pdfbox.contentstream.operator.state.Save;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.util.Matrix;

// 쪽 콘텐츠 스트림에서 이미지 XObject 를 그리는 위치(CTM)만 모은다 — 렌더하지 않는다.
// PDImageXObject 를 만들지 않는 게 핵심: PDFBox 는 JPX 이미지 객체를 만드는 순간 색공간을 읽으려고 이미지 전체를 디코드한다
// (2026-11-05 실측, 117쪽 스캔 추출 24.5s → COSStream 직접 접근 0.1s). 그래서 q·Q·cm·Do 네 연산자만 등록하고
// Do 는 리소스 사전에서 COSStream 을 그대로 꺼낸다. 폼 XObject 안쪽·인라인 이미지는 보지 않는다(호출측이 렌더로 대체).
final class ImagePlacementFinder extends PDFStreamEngine {

    // image 는 이미지 XObject 스트림, ctm 은 그릴 때의 변환 행렬(단위 정사각형 → 쪽 사용자 공간)
    record Placement(COSStream image, Matrix ctm) {
    }

    private final List<Placement> placements = new ArrayList<>();

    private ImagePlacementFinder() {
        addOperator(new Save(this));
        addOperator(new Restore(this));
        addOperator(new Concatenate(this));
        addOperator(new DrawImageOnly(this));
    }

    static List<Placement> find(PDPage page) throws IOException {
        ImagePlacementFinder finder = new ImagePlacementFinder();
        finder.processPage(page);
        return List.copyOf(finder.placements);
    }

    private static final class DrawImageOnly extends OperatorProcessor {

        DrawImageOnly(PDFStreamEngine context) {
            super(context);
        }

        @Override
        public void process(Operator operator, List<COSBase> operands) {
            if (operands.isEmpty() || !(operands.get(0) instanceof COSName name)) {
                return;
            }
            PDResources resources = getContext().getResources();
            if (resources == null) {
                return;
            }
            COSDictionary xObjects = resources.getCOSObject().getCOSDictionary(COSName.XOBJECT);
            if (xObjects != null && xObjects.getDictionaryObject(name) instanceof COSStream stream
                    && COSName.IMAGE.equals(stream.getCOSName(COSName.SUBTYPE))) {
                ImagePlacementFinder finder = (ImagePlacementFinder) getContext();
                finder.placements.add(new Placement(stream, getContext().getGraphicsState()
                        .getCurrentTransformationMatrix().clone()));
            }
        }

        @Override
        public String getName() {
            return "Do";
        }
    }
}
