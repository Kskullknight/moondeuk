package kr.moondeuk.api.review.workbench.api.dto;

// dev 프리미엄 토글 요청 — true 면 30일 구독, false 면 즉시 만료(DEV-634 워크벤치 전용)
public record PremiumToggleRequest(boolean enabled) {
}
