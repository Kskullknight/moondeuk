package kr.moondeuk.api.push.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

interface PushTokenJpaRepository extends JpaRepository<PushTokenJpaEntity, String> {

    List<PushTokenJpaEntity> findAllByMemberId(String memberId);

    void deleteByTokenAndMemberId(String token, String memberId);

    void deleteAllByMemberId(String memberId);
}
