package kr.moondeuk.api.content.infrastructure.office;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.OfficeDocumentParseException;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

import java.io.ByteArrayInputStream;
import java.io.IOException;

// 오피스 문서(doc·docx)의 본문 텍스트를 뽑는다 — 토큰 계산과 빈 문서 판정용이며, 모델에는 원본을 그대로 보낸다(DEV-475).
// POI는 형식마다 다른 런타임 예외(NotOfficeXmlFile·OfficeXmlFile·EncryptedDocument·RecordFormat 등)를 던지므로
// 전부 OfficeDocumentParseException 하나로 감싼다 — 호출자는 "읽을 수 없는 파일" 한 가지로만 안내한다.
public final class OfficeTextExtractor {

    public String extract(FileType fileType, byte[] bytes) {
        return switch (fileType) {
            case DOCX -> extractDocx(bytes);
            case DOC -> extractDoc(bytes);
            case MD, PDF, TXT, PPT, PPTX -> throw new IllegalArgumentException("오피스 문서가 아닙니다: " + fileType);
        };
    }

    private static String extractDocx(byte[] bytes) {
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(bytes));
             XWPFWordExtractor extractor = new XWPFWordExtractor(document)) {
            return extractor.getText();
        } catch (IOException | RuntimeException e) {
            throw new OfficeDocumentParseException(FileType.DOCX, e);
        }
    }

    private static String extractDoc(byte[] bytes) {
        try (HWPFDocument document = new HWPFDocument(new ByteArrayInputStream(bytes));
             WordExtractor extractor = new WordExtractor(document)) {
            return extractor.getText();
        } catch (IOException | RuntimeException e) {
            throw new OfficeDocumentParseException(FileType.DOC, e);
        }
    }
}
