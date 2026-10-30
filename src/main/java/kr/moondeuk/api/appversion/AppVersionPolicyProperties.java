package kr.moondeuk.api.appversion;

import org.springframework.boot.context.properties.ConfigurationProperties;

// 플랫폼별 최소 지원 앱 버전 — 이보다 낮은 앱은 업데이트 차단 화면을 띄운다.
// 설정 누락·공백이 출시 앱 전체를 막는 사고가 되지 않게 기본값은 아무도 막지 않는 0.0.0 이다.
@ConfigurationProperties(prefix = "app.version-policy")
public record AppVersionPolicyProperties(String iosMinVersion, String androidMinVersion) {

    private static final String NO_MINIMUM = "0.0.0";

    public AppVersionPolicyProperties {
        iosMinVersion = orNoMinimum(iosMinVersion);
        androidMinVersion = orNoMinimum(androidMinVersion);
    }

    private static String orNoMinimum(String version) {
        return version == null || version.isBlank() ? NO_MINIMUM : version.strip();
    }
}
