package kr.moondeuk.api.content.domain;

// 이미지 전달 규격 — 출처는 Bedrock Converse 제한 하나다(치수 8,000px·용량 3.75MB·요청당 20장).
// 우리 도메인 규칙이 아니라 전달 계약이므로, 위반 이미지는 거부하지 않고 규격에 맞춰 줄여서 통과시킨다.
// 잘못 주입되면 전 이미지가 오판되므로 부팅 시점에 실패시킨다.
public record ImageDeliveryLimits(int maxDimension, long maxBytes, int maxCount) {

    public ImageDeliveryLimits {
        if (maxDimension <= 0) {
            throw new IllegalArgumentException("maxDimension은 1 이상이어야 합니다: " + maxDimension);
        }
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes는 1 이상이어야 합니다: " + maxBytes);
        }
        if (maxCount <= 0) {
            throw new IllegalArgumentException("maxCount는 1 이상이어야 합니다: " + maxCount);
        }
    }

    public boolean fits(int width, int height, long bytes) {
        return width <= maxDimension && height <= maxDimension && bytes <= maxBytes;
    }
}
