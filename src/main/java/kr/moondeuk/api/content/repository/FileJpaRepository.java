package kr.moondeuk.api.content.repository;

import org.springframework.data.jpa.repository.JpaRepository;

interface FileJpaRepository extends JpaRepository<FileJpaEntity, String> {
}
