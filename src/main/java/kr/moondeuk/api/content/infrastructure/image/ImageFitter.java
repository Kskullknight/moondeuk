package kr.moondeuk.api.content.infrastructure.image;

import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.content.domain.ImageType;

// "이미 맞으면 손대지 않고, 안 맞을 때만 줄인다" — 그 조건을 안으로 삼켜
// 호출부가 if (needsDownscale)을 들고 있지 않게 한다. Downscaler가 아니라 Fitter인 이유.
// 노션을 모른다. 바이트와 규격만 안다 — pdf·pptx 이미지 추출(DEV-264/266)에서 그대로 재사용된다.
public interface ImageFitter {

    FittedImage fit(byte[] source, ImageType type, ImageDeliveryLimits limits);
}
