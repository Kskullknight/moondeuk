package kr.moondeuk.api.review.generation.application.rotation;

import org.springframework.boot.context.properties.ConfigurationProperties;

// 쪽 회전 보정(DEV-629) 설정 — enabled 는 운영 슬라이싱(PdfSlicingService) 적용 여부. 워크벤치 회전 판정은 이 값과 무관하게 판정한다.
// threshold: 고른 칸의 확률이 이 값 이상일 때만 돌린다(워크벤치 실측 정방향 0.92~1.0, 2026-10-16). model-id 는 Decisions API 가
// 받는 모델(2026-10 공개 베타는 gpt-6-luna 전용). long-edge-px·detail 은 판정 이미지 해상도.
// sample-pages: 운영 슬라이싱이 먼저 판정할 균등 표본 쪽수. 표본이 모두 정방향이면 나머지 쪽을 건너뛴다(RotationSamplePlan).
@ConfigurationProperties(prefix = "app.review.generation.pdf.rotation")
public record PdfRotationProperties(
        boolean enabled,
        Double threshold,
        String modelId,
        Integer longEdgePx,
        String detail,
        Integer samplePages
) {

    public PdfRotationProperties {
        threshold = threshold == null ? 0.7 : threshold;
        modelId = modelId == null || modelId.isBlank() ? "openai:gpt-6-luna" : modelId.strip();
        longEdgePx = longEdgePx == null ? 1024 : longEdgePx;
        detail = detail == null || detail.isBlank() ? "high" : detail.strip();
        samplePages = samplePages == null ? 5 : samplePages;
        if (threshold < 0 || threshold > 1) {
            throw new IllegalArgumentException("pdf.rotation.threshold 는 0~1: " + threshold);
        }
        if (longEdgePx < 128 || longEdgePx > 2048) {
            throw new IllegalArgumentException("pdf.rotation.long-edge-px 는 128~2048: " + longEdgePx);
        }
        if (samplePages < 1) {
            throw new IllegalArgumentException("pdf.rotation.sample-pages 는 1 이상: " + samplePages);
        }
    }
}
