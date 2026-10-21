package kr.moondeuk.api.review.workbench.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.workbench.application.staged.TrackCompareService.StartTrackCompare;

// 트랙 비교 시작 요청(DEV-630) — 옵션·모델·프롬프트는 운영 단계 기본값으로 고정이라 받지 않는다
public record StartTrackCompareRequest(
        @Schema(description = "콘텐츠(파일) ID — 운영 단계 경로가 받는 모든 형식", requiredMode = Schema.RequiredMode.REQUIRED)
        String fileId,
        @Schema(description = "실행 메모(선택)")
        String label,
        @Schema(description = "true 면 전사·청킹 캐시를 무시하고 다시 만든다(기본 false)")
        Boolean noCache
) {

    public StartTrackCompare toCommand() {
        return new StartTrackCompare(fileId, label, Boolean.TRUE.equals(noCache));
    }
}
