package kr.moondeuk.api.member.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "회원 설정 수정 요청 — lockscreenEnabled와 notificationGranted 중 최소 하나는 포함해야 한다")
public record UpdateMemberSettingRequest(
        @Schema(description = "잠금화면 사용 여부 (미포함 시 유지)") Boolean lockscreenEnabled,
        @Schema(description = "알림 권한 허용 여부 (미포함 시 유지)") Boolean notificationGranted) {
}
