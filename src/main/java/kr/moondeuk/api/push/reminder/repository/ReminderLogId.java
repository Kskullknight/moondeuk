package kr.moondeuk.api.push.reminder.repository;

import java.io.Serializable;
import java.util.Objects;

class ReminderLogId implements Serializable {

    String memberId;
    String kind;

    protected ReminderLogId() {
    }

    ReminderLogId(String memberId, String kind) {
        this.memberId = memberId;
        this.kind = kind;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ReminderLogId other
                && Objects.equals(memberId, other.memberId)
                && Objects.equals(kind, other.kind);
    }

    @Override
    public int hashCode() {
        return Objects.hash(memberId, kind);
    }
}
