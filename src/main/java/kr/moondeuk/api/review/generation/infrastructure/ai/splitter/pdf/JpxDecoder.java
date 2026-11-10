package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import java.awt.image.BufferedImage;
import java.util.Optional;

// JPEG 2000 코드스트림(JP2 상자 또는 J2K)을 해상도 단계 reduce 만큼 줄여 디코드한다 — reduce=2 면 가로·세로 1/4.
// 실패·미설치는 예외 대신 빈 값(호출측이 PDFBox 렌더로 대체)
public interface JpxDecoder {

    Optional<BufferedImage> decode(byte[] jpx, int reduce);
}
