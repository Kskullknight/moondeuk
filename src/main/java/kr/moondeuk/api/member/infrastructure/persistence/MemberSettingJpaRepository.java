package kr.moondeuk.api.member.infrastructure.persistence;

import kr.moondeuk.api.member.domain.MemberSetting;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MemberSettingJpaRepository extends JpaRepository<MemberSetting, String> {
}
