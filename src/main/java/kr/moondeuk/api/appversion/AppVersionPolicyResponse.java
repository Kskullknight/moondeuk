package kr.moondeuk.api.appversion;

import io.swagger.v3.oas.annotations.media.Schema;

public record AppVersionPolicyResponse(Platform ios, Platform android) {

    public record Platform(
            @Schema(description = "최소 지원 버전(major.minor.patch). 앱 버전이 이보다 낮으면 업데이트 차단 화면", example = "2.0.0")
            String minVersion) {
    }

    public static AppVersionPolicyResponse from(AppVersionPolicyProperties properties) {
        return new AppVersionPolicyResponse(
                new Platform(properties.iosMinVersion()),
                new Platform(properties.androidMinVersion()));
    }
}
