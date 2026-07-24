package kr.moondeuk.api.member.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "member_setting")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MemberSetting {

    @Id
    @Column(name = "member_id")
    private String memberId;

    @Column(name = "lockscreen_enabled", nullable = false)
    private boolean lockscreenEnabled;

    @Column(name = "notification_granted", nullable = false)
    private boolean notificationGranted;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static MemberSetting createDefault(String memberId) {
        MemberSetting setting = new MemberSetting();
        setting.memberId = memberId;
        setting.lockscreenEnabled = false;
        setting.notificationGranted = false;
        Instant now = Instant.now();
        setting.createdAt = now;
        setting.updatedAt = now;
        return setting;
    }

    public void update(Boolean lockscreenEnabled, Boolean notificationGranted) {
        if (lockscreenEnabled != null) {
            this.lockscreenEnabled = lockscreenEnabled;
        }
        if (notificationGranted != null) {
            this.notificationGranted = notificationGranted;
        }
        this.updatedAt = Instant.now();
    }
}
