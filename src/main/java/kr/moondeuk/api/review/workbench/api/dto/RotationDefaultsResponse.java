package kr.moondeuk.api.review.workbench.api.dto;

import kr.moondeuk.api.review.workbench.domain.rotation.RotationOptions;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationPrompts;

// 회전 판정 기본값 — 콘솔 입력란·textarea 초기값. maxPages 는 한 실행의 쪽 수 상한
public record RotationDefaultsResponse(RotationOptions options, RotationPrompts prompts, String model, int maxPages) {
}
