package kr.moondeuk.api.member.infrastructure.persistence;

import kr.moondeuk.api.member.domain.MemberSetting;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import(JpaMemberSettingRepository.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class MemberSettingPersistenceTest extends AbstractIntegrationTest {

    @Autowired
    JpaMemberSettingRepository memberSettingRepository;

    @Nested
    class 설정_저장과_조회 {

        @Test
        void 저장한_설정을_회원_식별자로_조회한다() {
            // given
            MemberSetting setting = MemberSetting.createDefault("member-setting-1");
            setting.update(true, true);
            memberSettingRepository.save(setting);

            // when
            Optional<MemberSetting> found = memberSettingRepository.findByMemberId("member-setting-1");

            // then
            assertThat(found).isPresent();
            assertThat(found.get().getMemberId()).isEqualTo("member-setting-1");
            assertThat(found.get().isLockscreenEnabled()).isTrue();
            assertThat(found.get().isNotificationGranted()).isTrue();
            assertThat(found.get().getCreatedAt()).isNotNull();
            assertThat(found.get().getUpdatedAt()).isNotNull();
        }

        @Test
        void 없는_회원은_빈_값을_반환한다() {
            // when
            Optional<MemberSetting> found = memberSettingRepository.findByMemberId("unknown-member");

            // then
            assertThat(found).isEmpty();
        }
    }
}
