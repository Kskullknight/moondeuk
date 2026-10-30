package kr.moondeuk.api.appversion;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AppVersionPolicyTest {

    @Test
    void 플랫폼별_최소_버전을_설정값에서_내려준다() {
        AppVersionPolicyResponse response =
                AppVersionPolicyResponse.from(new AppVersionPolicyProperties("2.0.0", "2.0.1"));

        assertThat(response.ios().minVersion()).isEqualTo("2.0.0");
        assertThat(response.android().minVersion()).isEqualTo("2.0.1");
    }

    // 설정 누락이 출시 앱 전체를 막는 사고가 되지 않게 — 기본값은 아무도 막지 않는 0.0.0
    @Test
    void 설정이_없으면_최소_버전은_0_0_0이다() {
        AppVersionPolicyResponse response =
                AppVersionPolicyResponse.from(new AppVersionPolicyProperties(null, " "));

        assertThat(response.ios().minVersion()).isEqualTo("0.0.0");
        assertThat(response.android().minVersion()).isEqualTo("0.0.0");
    }
}
