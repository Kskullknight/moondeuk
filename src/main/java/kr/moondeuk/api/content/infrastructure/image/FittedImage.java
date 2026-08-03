package kr.moondeuk.api.content.infrastructure.image;

import kr.moondeuk.api.content.domain.ImageType;

// 규격에 맞춘 결과물. 축소가 일어났다면 원본이 아니라 파생본이며 형식도 바뀔 수 있다(WebP·GIF → PNG/JPEG).
// downscaled: 축소·재인코딩이 일어났는지(원본 무변경이면 false). 관측·저장용으로 함께 전달한다.
// 치수를 판정할 수 없는 OTHER는 width/height가 0이다.
public record FittedImage(byte[] bytes, ImageType type, int width, int height, boolean downscaled) {
}
