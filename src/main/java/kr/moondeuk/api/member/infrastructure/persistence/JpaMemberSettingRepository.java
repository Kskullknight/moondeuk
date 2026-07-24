package kr.moondeuk.api.member.infrastructure.persistence;

import kr.moondeuk.api.member.domain.MemberSetting;
import kr.moondeuk.api.member.domain.repository.MemberSettingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class JpaMemberSettingRepository implements MemberSettingRepository {

    private final MemberSettingJpaRepository memberSettingJpaRepository;

    @Override
    public Optional<MemberSetting> findByMemberId(String memberId) {
        return memberSettingJpaRepository.findById(memberId);
    }

    @Override
    public MemberSetting save(MemberSetting setting) {
        return memberSettingJpaRepository.save(setting);
    }
}
