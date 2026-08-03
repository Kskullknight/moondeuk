package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.api.dto.MemberSettingResponse;
import kr.moondeuk.api.member.api.dto.UpdateMemberSettingRequest;
import kr.moondeuk.api.member.domain.MemberSetting;
import kr.moondeuk.api.member.domain.repository.MemberSettingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MemberSettingServiceTest {

    InMemoryMemberSettingRepository settingRepository;
    MemberSettingService memberSettingService;

    @BeforeEach
    void setUp() {
        settingRepository = new InMemoryMemberSettingRepository();
        memberSettingService = new MemberSettingService(settingRepository);
    }

    @Nested
    class 설정_조회 {

        @Test
        void 저장된_설정이_없으면_기본값을_반환하고_저장하지_않는다() {
            // when
            MemberSettingResponse response = memberSettingService.getSettings("member-1");

            // then
            assertThat(response.lockscreenEnabled()).isFalse();
            assertThat(response.notificationGranted()).isFalse();
            assertThat(settingRepository.saveCount).isZero();
        }

        @Test
        void 저장된_설정이_있으면_그_값을_반환한다() {
            // given
            MemberSetting existing = MemberSetting.createDefault("member-1");
            existing.update(true, true);
            settingRepository.save(existing);

            // when
            MemberSettingResponse response = memberSettingService.getSettings("member-1");

            // then
            assertThat(response.lockscreenEnabled()).isTrue();
            assertThat(response.notificationGranted()).isTrue();
        }
    }

    @Nested
    class 설정_수정 {

        @Test
        void 설정이_없으면_기본값을_upsert하며_변경을_적용한다() {
            // when
            MemberSettingResponse response = memberSettingService.updateSettings(
                    "member-1", new UpdateMemberSettingRequest(true, true));

            // then
            assertThat(response.lockscreenEnabled()).isTrue();
            assertThat(response.notificationGranted()).isTrue();
            assertThat(settingRepository.findByMemberId("member-1")).isPresent();
        }

        @Test
        void 포함된_필드만_변경하고_나머지는_유지한다() {
            // given
            MemberSetting existing = MemberSetting.createDefault("member-1");
            existing.update(true, true);
            settingRepository.save(existing);

            // when — notification만 false로, lockscreen은 null
            MemberSettingResponse response = memberSettingService.updateSettings(
                    "member-1", new UpdateMemberSettingRequest(null, false));

            // then
            assertThat(response.lockscreenEnabled()).isTrue();
            assertThat(response.notificationGranted()).isFalse();
        }

        @Test
        void 두_필드가_모두_null이면_IllegalArgumentException을_던진다() {
            // when & then
            assertThatThrownBy(() -> memberSettingService.updateSettings(
                    "member-1", new UpdateMemberSettingRequest(null, null)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    static class InMemoryMemberSettingRepository implements MemberSettingRepository {

        private final Map<String, MemberSetting> store = new HashMap<>();
        int saveCount;

        @Override
        public Optional<MemberSetting> findByMemberId(String memberId) {
            return Optional.ofNullable(store.get(memberId));
        }

        @Override
        public MemberSetting save(MemberSetting setting) {
            saveCount++;
            store.put(setting.getMemberId(), setting);
            return setting;
        }
    }
}
