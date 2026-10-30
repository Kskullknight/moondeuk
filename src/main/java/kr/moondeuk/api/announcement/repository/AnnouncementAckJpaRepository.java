package kr.moondeuk.api.announcement.repository;

import org.springframework.data.jpa.repository.JpaRepository;

interface AnnouncementAckJpaRepository extends JpaRepository<AnnouncementAckJpaEntity, AnnouncementAckId> {
}
