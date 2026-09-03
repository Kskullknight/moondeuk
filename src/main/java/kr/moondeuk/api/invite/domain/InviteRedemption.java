package kr.moondeuk.api.invite.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import kr.moondeuk.api.member.domain.LoginProvider;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;

/**
 * 초대 귀속 기록. 회원 하드 삭제(purge) 후에도 row를 남겨 재가입 중복 보상을 차단해야 하므로
 * member FK를 걸지 않고, purge 시 member id 컬럼만 익명화한다.
 */
@Entity
@Table(name = "invite_redemption",
        uniqueConstraints = @UniqueConstraint(name = "uk_invite_redemption_pair", columnNames = "pair_key"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class InviteRedemption {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "inviter_member_id")
    private String inviterMemberId;

    @Column(name = "invitee_member_id", unique = true)
    private String inviteeMemberId;

    @Column(name = "invitee_subject_hash", nullable = false, unique = true)
    private String inviteeSubjectHash;

    /**
     * 순서 무관 (inviter, invitee) 쌍 키 — 맞초대(A↔B 상호 귀속) 이중 보상을 DB UNIQUE로 차단한다(DEV-476).
     * 익명화되면 null(UNIQUE는 null 다중 허용).
     */
    @Column(name = "pair_key", length = 73)
    private String pairKey;

    @Column(nullable = false)
    private String code;

    @Column(name = "redeemed_at", nullable = false, updatable = false)
    private Instant redeemedAt;

    public static InviteRedemption record(String inviterMemberId, String inviteeMemberId,
                                          String inviteeSubjectHash, String code) {
        InviteRedemption redemption = new InviteRedemption();
        redemption.inviterMemberId = inviterMemberId;
        redemption.inviteeMemberId = inviteeMemberId;
        redemption.inviteeSubjectHash = inviteeSubjectHash;
        redemption.pairKey = pairKeyOf(inviterMemberId, inviteeMemberId);
        redemption.code = code;
        redemption.redeemedAt = Instant.now();
        return redemption;
    }

    public static String subjectHashOf(LoginProvider provider, String externalSubject) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(
                    (provider.name() + ":" + externalSubject).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 미지원 JVM", e);
        }
    }

    private static String pairKeyOf(String a, String b) {
        return a.compareTo(b) <= 0 ? a + ":" + b : b + ":" + a;
    }

    public void anonymizeMember(String memberId) {
        if (Objects.equals(memberId, inviterMemberId)) {
            inviterMemberId = null;
            pairKey = null;
        }
        if (Objects.equals(memberId, inviteeMemberId)) {
            inviteeMemberId = null;
            pairKey = null;
        }
    }
}
