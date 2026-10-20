package kr.moondeuk.api.content.application.dto;

import kr.moondeuk.api.content.domain.Content;

// 업로드 확정 결과(DEV-645) — 저장된 콘텐츠와, 업로드 때 잰 토큰으로 환산한 퀴즈 생성 크레딧.
// 생성 요청은 같은 토큰으로 과금하므로 앱이 이 값으로 차감량을 안내할 수 있다.
public record UploadedContent(Content content, int credits) {
}
