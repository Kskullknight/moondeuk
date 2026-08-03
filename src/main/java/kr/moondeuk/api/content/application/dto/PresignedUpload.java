package kr.moondeuk.api.content.application.dto;

// presign 발급 결과. 컨트롤러가 이를 응답 DTO로 변환한다.
public record PresignedUpload(String contentId, String uploadUrl, long expiresInSeconds) {
}
