package kr.moondeuk.api.push.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

interface PushScheduleJpaRepository extends JpaRepository<PushScheduleJpaEntity, String> {

    List<PushScheduleJpaEntity> findAllByNextDueAtLessThanEqual(Instant now);
}
