package kr.moondeuk.api.member.domain.repository;

import kr.moondeuk.api.member.domain.MemberSetting;

import java.util.Optional;

public interface MemberSettingRepository {

    Optional<MemberSetting> findByMemberId(String memberId);

    MemberSetting save(MemberSetting setting);
}
