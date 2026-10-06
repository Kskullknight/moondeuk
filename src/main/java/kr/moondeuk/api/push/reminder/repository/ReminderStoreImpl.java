package kr.moondeuk.api.push.reminder.repository;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

@Repository
public class ReminderStoreImpl implements ReminderStore {

    private final ReminderLogJpaRepository logJpa;
    private final ReminderSettingJpaRepository settingJpa;

    public ReminderStoreImpl(ReminderLogJpaRepository logJpa, ReminderSettingJpaRepository settingJpa) {
        this.logJpa = logJpa;
        this.settingJpa = settingJpa;
    }

    @Override
    public Optional<Instant> lastSentAt(String memberId, String kind) {
        return logJpa.findById(new ReminderLogId(memberId, kind)).map(e -> e.sentAt);
    }

    @Override
    @Transactional
    public void markSent(String memberId, String kind, Instant sentAt) {
        logJpa.save(new ReminderLogJpaEntity(memberId, kind, sentAt));
    }

    @Override
    public boolean reminderEnabled(String memberId) {
        return settingJpa.findById(memberId).map(e -> e.enabled).orElse(true);
    }

    @Override
    @Transactional
    public void setReminderEnabled(String memberId, boolean enabled) {
        settingJpa.save(new ReminderSettingJpaEntity(memberId, enabled, Instant.now()));
    }

    @Override
    @Transactional
    public void deleteAllByMemberId(String memberId) {
        logJpa.deleteAllByMemberId(memberId);
        settingJpa.deleteById(memberId);
    }
}
