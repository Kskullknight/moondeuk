package kr.moondeuk.api.member.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.member.domain.MemberSetting;

@Schema(description = "회원 설정 응답")
public record MemberSettingResponse(
        @Schema(description = "잠금화면 사용 여부") boolean lockscreenEnabled,
        @Schema(description = "알림 권한 허용 여부") boolean notificationGranted) {

    public static MemberSettingResponse from(MemberSetting setting) {
        return new MemberSettingResponse(setting.isLockscreenEnabled(), setting.isNotificationGranted());
    }
}
