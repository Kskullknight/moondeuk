package kr.moondeuk.api.league.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueLifecycle;

// 리그 원본(DEV-668, V24·V25·V26). 상태는 lifecycle + starts_at·ends_at 으로 파생.
@Entity
@Table(name = "league")
class LeagueJpaEntity {
    @Id
    @Column(name = "league_id", length = 36)
    String id;
    @Column(name = "title", nullable = false, length = 200)
    String title;
    @Column(name = "folder_id", length = 36)
    String folderId;
    @Column(name = "creator_member_id", nullable = false, length = 36)
    String creatorMemberId;
    @Column(name = "join_mode", nullable = false, length = 20)
    String joinMode;
    @Column(name = "starts_at", nullable = false)
    Instant startsAt;
    @Column(name = "ends_at", nullable = false)
    Instant endsAt;
    @Column(name = "created_at", nullable = false)
    Instant createdAt;
    @Column(name = "lifecycle", nullable = false, length = 20)
    String lifecycle;
    @Column(name = "generation_job_id", length = 36)
    String generationJobId;
    @Column(name = "invite_code", length = 6)
    String inviteCode;
    @Column(name = "official", nullable = false)
    boolean official;
    @Column(name = "start_now", nullable = false)
    boolean startNow;

    protected LeagueJpaEntity() {
    }

    static LeagueJpaEntity from(League l) {
        LeagueJpaEntity e = new LeagueJpaEntity();
        e.id = l.getId();
        e.title = l.getTitle();
        e.folderId = l.getFolderId();
        e.creatorMemberId = l.getCreatorMemberId();
        e.joinMode = l.getJoinMode().name();
        e.startsAt = l.getStartsAt();
        e.endsAt = l.getEndsAt();
        e.createdAt = l.getCreatedAt();
        e.lifecycle = l.getLifecycle().name();
        e.generationJobId = l.getGenerationJobId();
        e.inviteCode = l.getInviteCode();
        e.official = l.isOfficial();
        e.startNow = l.isStartNow();
        return e;
    }

    League toLeague() {
        return League.reconstitute(id, title, folderId, creatorMemberId, LeagueJoinMode.valueOf(joinMode),
                startsAt, endsAt, createdAt, LeagueLifecycle.valueOf(lifecycle), generationJobId, inviteCode, official,
                startNow);
    }
}
