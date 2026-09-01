package kr.moondeuk.api.member.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import kr.moondeuk.api.member.exception.MemberNotWithdrawnException;
import kr.moondeuk.api.member.exception.RestoreGracePeriodExpiredException;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;



@Entity
@Table(name = "member",
        uniqueConstraints = @UniqueConstraint(columnNames = {"provider", "external_subject"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Member {

    @Id
    @Column(name = "member_id")
    private String memberId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private LoginProvider provider;

    @Column(name = "external_subject", nullable = false)
    private String externalSubject;

    @Column(nullable = false)
    private Email email;

    @Column(name = "onboard_completed", nullable = false)
    private boolean onboardCompleted;

    @Column(name = "terms_agreed", nullable = false)
    private boolean termsAgreed;

    @Column(name = "terms_agreed_at")
    private Instant termsAgreedAt;

    @Column(name = "terms_version", length = 20)
    private String termsVersion;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    // 탈퇴 시 애플 연결 해제(revoke)용 — 애플 로그인 때 authorization code를 교환해 보관 (DEV-448)
    @Column(name = "apple_refresh_token", length = 1024)
    private String appleRefreshToken;

    public static final Duration RESTORE_GRACE_PERIOD = Duration.ofDays(30);

    public static Member register(LoginProvider provider, String externalSubject, Email email) {
        Member member = new Member();
        member.memberId = UUID.randomUUID().toString();
        member.provider = provider;
        member.externalSubject = externalSubject;
        member.email = email;
        member.onboardCompleted = false;
        member.termsAgreed = false;
        member.createdAt = Instant.now();
        return member;
    }

    public void updateEmail(Email email) {
        this.email = email;
    }

    public void completeOnboarding() {
        this.onboardCompleted = true;
    }

    // 동시 요청 시 시각은 나중 요청으로 기록될 수 있다(상태 기준 멱등만 보장 - 낙관적 잠금 없음)
    public void agreeToTerms(String version) {
        if (termsAgreed && version.equals(termsVersion)) {
            return; // 같은 버전 재동의는 최초 동의 시각을 보존한다
        }
        this.termsAgreed = true;
        this.termsVersion = version;
        this.termsAgreedAt = Instant.now();
    }

    public boolean hasAgreedTo(String currentVersion) {
        return termsAgreed && currentVersion.equals(termsVersion);
    }

    public void withdraw() {
        this.deletedAt = Instant.now();
    }

    public boolean isGracePeriodExpired() {
        return deletedAt != null
                && deletedAt.isBefore(Instant.now().minus(RESTORE_GRACE_PERIOD));
    }

    public boolean isRestorable() {
        return deletedAt != null
                && !deletedAt.isBefore(Instant.now().minus(RESTORE_GRACE_PERIOD));
    }

    public void restore() {
        if (!isWithdrawn()) {                       // 이미 있는 메서드 재사용
            throw new MemberNotWithdrawnException(memberId);
        }
        if (isGracePeriodExpired()) {
            throw new RestoreGracePeriodExpiredException(memberId);
        }
        this.deletedAt = null;
    }

    public boolean isWithdrawn() {
        return deletedAt != null;
    }

    public void archiveAppleRefreshToken(String refreshToken) {
        this.appleRefreshToken = refreshToken;
    }

    public void clearAppleRefreshToken() {
        this.appleRefreshToken = null;
    }
}
