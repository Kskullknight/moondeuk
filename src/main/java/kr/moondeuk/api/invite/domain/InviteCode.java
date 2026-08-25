package kr.moondeuk.api.invite.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "invite_code")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class InviteCode {

    @Id
    @Column(name = "member_id")
    private String memberId;

    @Column(nullable = false, unique = true)
    private String code;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public static InviteCode issue(String memberId, String code) {
        InviteCode inviteCode = new InviteCode();
        inviteCode.memberId = memberId;
        inviteCode.code = code;
        inviteCode.createdAt = Instant.now();
        return inviteCode;
    }
}
