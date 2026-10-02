package kr.moondeuk.api.push.reminder.repository;

import java.time.Instant;
import java.util.Optional;

public interface ReminderStore {

    Optional<Instant> lastSentAt(String memberId, String kind);

    void markSent(String memberId, String kind, Instant sentAt);

    boolean reminderEnabled(String memberId);

    void setReminderEnabled(String memberId, boolean enabled);

    void deleteAllByMemberId(String memberId);
}
