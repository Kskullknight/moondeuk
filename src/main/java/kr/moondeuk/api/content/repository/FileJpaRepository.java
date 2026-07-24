package kr.moondeuk.api.content.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

interface FileJpaRepository extends JpaRepository<FileJpaEntity, String> {

    Optional<FileJpaEntity> findByMemberIdAndNotionPageId(String memberId, String notionPageId);
}
