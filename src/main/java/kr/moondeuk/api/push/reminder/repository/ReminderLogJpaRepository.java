package kr.moondeuk.api.push.reminder.repository;

import org.springframework.data.jpa.repository.JpaRepository;

interface ReminderLogJpaRepository extends JpaRepository<ReminderLogJpaEntity, ReminderLogId> {

    void deleteAllByMemberId(String memberId);
}
