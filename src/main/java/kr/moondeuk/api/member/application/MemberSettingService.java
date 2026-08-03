package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.api.dto.MemberSettingResponse;
import kr.moondeuk.api.member.api.dto.UpdateMemberSettingRequest;
import kr.moondeuk.api.member.domain.MemberSetting;
import kr.moondeuk.api.member.domain.repository.MemberSettingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MemberSettingService {

    private final MemberSettingRepository memberSettingRepository;

    @Transactional(readOnly = true)
    public MemberSettingResponse getSettings(String memberId) {
        return memberSettingRepository.findByMemberId(memberId)
                .map(MemberSettingResponse::from)
                .orElse(new MemberSettingResponse(false, false));
    }

    @Transactional
    public MemberSettingResponse updateSettings(String memberId, UpdateMemberSettingRequest request) {
        if (request.lockscreenEnabled() == null && request.notificationGranted() == null) {
            throw new IllegalArgumentException(
                    "lockscreenEnabled와 notificationGranted 중 최소 하나는 포함해야 합니다.");
        }
        MemberSetting setting = memberSettingRepository.findByMemberId(memberId)
                .orElseGet(() -> MemberSetting.createDefault(memberId));
        setting.update(request.lockscreenEnabled(), request.notificationGranted());
        return MemberSettingResponse.from(memberSettingRepository.save(setting));
    }
}
