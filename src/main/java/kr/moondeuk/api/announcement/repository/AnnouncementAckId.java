package kr.moondeuk.api.announcement.repository;

import java.io.Serializable;
import java.util.Objects;

class AnnouncementAckId implements Serializable {

    Long announcementId;
    String memberId;

    protected AnnouncementAckId() {
    }

    AnnouncementAckId(Long announcementId, String memberId) {
        this.announcementId = announcementId;
        this.memberId = memberId;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof AnnouncementAckId other
                && Objects.equals(announcementId, other.announcementId)
                && Objects.equals(memberId, other.memberId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(announcementId, memberId);
    }
}
