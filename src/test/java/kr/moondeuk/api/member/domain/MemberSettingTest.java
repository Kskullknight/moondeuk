package kr.moondeuk.api.member.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class MemberSettingTest {

    @Nested
    class 기본_설정_생성 {

        @Test
        void 회원_식별자로_기본_설정을_생성한다() {
            // when
            MemberSetting setting = MemberSetting.createDefault("member-1");

            // then
            assertThat(setting.getMemberId()).isEqualTo("member-1");
            assertThat(setting.isLockscreenEnabled()).isFalse();
            assertThat(setting.isNotificationGranted()).isFalse();
            assertThat(setting.getCreatedAt()).isNotNull();
            assertThat(setting.getUpdatedAt()).isNotNull();
        }
    }

    @Nested
    class 설정_수정 {

        @Test
        void 포함된_필드만_변경하고_null_필드는_유지한다() {
            // given
            MemberSetting setting = MemberSetting.createDefault("member-1");

            // when — lockscreen만 갱신, notification은 null
            setting.update(true, null);

            // then
            assertThat(setting.isLockscreenEnabled()).isTrue();
            assertThat(setting.isNotificationGranted()).isFalse();
        }

        @Test
        void 두_필드를_모두_변경한다() {
            // given
            MemberSetting setting = MemberSetting.createDefault("member-1");

            // when
            setting.update(true, true);

            // then
            assertThat(setting.isLockscreenEnabled()).isTrue();
            assertThat(setting.isNotificationGranted()).isTrue();
        }

        @Test
        void 수정하면_updatedAt이_갱신된다() {
            // given
            MemberSetting setting = MemberSetting.createDefault("member-1");
            Instant before = setting.getUpdatedAt();

            // when
            setting.update(true, null);

            // then
            assertThat(setting.getUpdatedAt()).isAfterOrEqualTo(before);
        }
    }
}
