package kr.moondeuk.api.league.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import kr.moondeuk.api.league.exception.LeagueAlreadyStartedException;
import kr.moondeuk.api.league.exception.LeagueInvalidPeriodException;
import kr.moondeuk.api.league.exception.LeagueInvalidTitleException;
import kr.moondeuk.api.league.exception.LeagueNotCreatorException;
import lombok.Getter;

// 리그: 리그 문제집 하나를 기간 안에 풀어 겨룬다. 시작(startsAt)과 함께 전체 문제가 열리고 종료(endsAt) 전까지 언제든 이어서 푼다.
// 하루 배정 없음. 기간 경계는 KST 자정 — startsAt = startDate 00:00, endsAt = (endDate+1) 00:00(배타).
// 운영 리그(official)는 관리자가 운영 폴더로 열어 처음부터 READY, 사용자 리그는 생성 잡과 함께 PREPARING 으로 생긴다(리그 v3).
// 사용자 리그는 시작·종료를 분 단위 시각으로 정하거나(예약 시작), 종료만 정하고 생성이 끝난 순간 시작한다(바로 시작, v3.1).
// 상태는 lifecycle + 시각으로 파생한다(statusAt).
@Getter
public class League {
    public static final ZoneId KST = ZoneId.of("Asia/Seoul");
    // 운영 리그 개설 시 폴더 활성 문항 최소 수. 사용자 리그는 최소 수가 없다.
    public static final int MIN_QUIZ_COUNT = 10;
    public static final int TITLE_MAX = 200;
    // 바로 시작 리그는 생성이 종료 1시간 전까지 끝나야 연다 — 그 뒤 성공하거나 그때까지 준비 중이면 취소.
    public static final Duration START_NOW_CUTOFF = Duration.ofHours(1);

    String id;
    String title;
    String folderId;
    String creatorMemberId;
    LeagueJoinMode joinMode;
    Instant startsAt;
    Instant endsAt;
    Instant createdAt;
    LeagueLifecycle lifecycle;
    String generationJobId;
    String inviteCode;
    boolean official;
    // 바로 시작(v3.1). 준비 중엔 startsAt 이 임시값(개설 시각)이고, 생성 성공 시각으로 확정된다.
    boolean startNow;

    League(String id, String title, String folderId, String creatorMemberId, LeagueJoinMode joinMode,
           Instant startsAt, Instant endsAt, Instant createdAt, LeagueLifecycle lifecycle,
           String generationJobId, String inviteCode, boolean official, boolean startNow) {
        this.id = id;
        this.title = title;
        this.folderId = folderId;
        this.creatorMemberId = creatorMemberId;
        this.joinMode = joinMode;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.createdAt = createdAt;
        this.lifecycle = lifecycle;
        this.generationJobId = generationJobId;
        this.inviteCode = inviteCode;
        this.official = official;
        this.startNow = startNow;
    }

    // 운영 리그(관리자 개설): PUBLIC·READY. 시작일은 내일 이후, 종료일 ≥ 시작일.
    public static League create(String title, String folderId, String creatorMemberId,
                                LocalDate startDate, LocalDate endDate, Instant now) {
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("리그 제목은 비어 있을 수 없습니다.");
        }
        requireStartAfterToday(startDate, now);
        requireEndNotBeforeStart(startDate, endDate);
        return new League(UUID.randomUUID().toString(), title.trim(), folderId, creatorMemberId,
                LeagueJoinMode.PUBLIC, startOf(startDate), endOf(endDate), now, LeagueLifecycle.READY,
                null, null, true, false);
    }

    // 사용자 리그: 폴더 없이 PREPARING 으로 생긴다 — 생성 잡이 끝나면 completePreparation 으로 폴더가 붙는다.
    // 시각 범위(분 단위 버림·시작 상한·기간)는 MemberLeagueRules 가 검사한다. inviteCode 는 공개·코드 리그 모두.
    // 바로 시작이면 startsAt 을 무시하고 개설 시각을 임시 시작으로 둔다(생성 성공 시 확정).
    public static League createByMember(String id, String title, String creatorMemberId, LeagueJoinMode joinMode,
                                        String inviteCode, boolean startNow, Instant startsAt, Instant endsAt,
                                        String generationJobId, Instant now) {
        String trimmed = validTitle(title);
        if (endsAt == null) {
            throw new LeagueInvalidPeriodException("종료 시각이 없습니다.");
        }
        if (!startNow && startsAt == null) {
            throw new LeagueInvalidPeriodException("시작 시각이 없습니다.");
        }
        return new League(id, trimmed, null, creatorMemberId, joinMode, startNow ? now : startsAt, endsAt, now,
                LeagueLifecycle.PREPARING, generationJobId, inviteCode, false,
                startNow);
    }

    // 기존 문제집으로 여는 사용자 리그: 리그 문제집(복사본)이 이미 있으니 생성 잡 없이 처음부터 READY.
    // 바로 시작이면 개설 시각이 곧 시작 시각(초 단위 버림 — starts_at 컬럼)이라 곧바로 RUNNING.
    public static League createFromFolder(String id, String title, String creatorMemberId, LeagueJoinMode joinMode,
                                          String inviteCode, boolean startNow, Instant startsAt, Instant endsAt,
                                          String folderId, Instant now) {
        String trimmed = validTitle(title);
        if (endsAt == null) {
            throw new LeagueInvalidPeriodException("종료 시각이 없습니다.");
        }
        if (!startNow && startsAt == null) {
            throw new LeagueInvalidPeriodException("시작 시각이 없습니다.");
        }
        return new League(id, trimmed, folderId, creatorMemberId, joinMode,
                startNow ? now.truncatedTo(ChronoUnit.SECONDS) : startsAt, endsAt, now,
                LeagueLifecycle.READY, null, inviteCode, false, startNow);
    }

    // 사용자 리그 제목: trim 후 1~200자.
    public static String validTitle(String title) {
        String trimmed = title == null ? "" : title.trim();
        if (trimmed.isEmpty() || trimmed.length() > TITLE_MAX) {
            throw new LeagueInvalidTitleException("리그 제목은 1~" + TITLE_MAX + "자여야 합니다.");
        }
        return trimmed;
    }

    // 운영 리그 복원(READY·official) — 기존 호출부 호환.
    public static League reconstitute(String id, String title, String folderId, String creatorMemberId,
                                      LeagueJoinMode joinMode, Instant startsAt, Instant endsAt, Instant createdAt) {
        return new League(id, title, folderId, creatorMemberId, joinMode, startsAt, endsAt, createdAt,
                LeagueLifecycle.READY, null, null, true, false);
    }

    public static League reconstitute(String id, String title, String folderId, String creatorMemberId,
                                      LeagueJoinMode joinMode, Instant startsAt, Instant endsAt, Instant createdAt,
                                      LeagueLifecycle lifecycle, String generationJobId, String inviteCode,
                                      boolean official) {
        return reconstitute(id, title, folderId, creatorMemberId, joinMode, startsAt, endsAt, createdAt, lifecycle,
                generationJobId, inviteCode, official, false);
    }

    public static League reconstitute(String id, String title, String folderId, String creatorMemberId,
                                      LeagueJoinMode joinMode, Instant startsAt, Instant endsAt, Instant createdAt,
                                      LeagueLifecycle lifecycle, String generationJobId, String inviteCode,
                                      boolean official, boolean startNow) {
        return new League(id, title, folderId, creatorMemberId, joinMode, startsAt, endsAt, createdAt, lifecycle,
                generationJobId, inviteCode, official, startNow);
    }

    static void requireStartAfterToday(LocalDate startDate, Instant now) {
        if (startDate == null) {
            throw new LeagueInvalidPeriodException("시작일이 없습니다.");
        }
        // 시작일은 내일 이후 — 오늘로 개설하면 00:00 이 이미 지나 즉시 RUNNING 이 되어 아무도 참가·삭제할 수 없는 빈 리그가 남는다.
        LocalDate today = todayAt(now);
        if (!startDate.isAfter(today)) {
            throw new LeagueInvalidPeriodException("시작일은 오늘(" + today + ") 다음 날부터 가능합니다: " + startDate);
        }
    }

    static void requireEndNotBeforeStart(LocalDate startDate, LocalDate endDate) {
        if (endDate == null) {
            throw new LeagueInvalidPeriodException("종료일이 없습니다.");
        }
        if (endDate.isBefore(startDate)) {
            throw new LeagueInvalidPeriodException("종료일이 시작일보다 빠릅니다: " + startDate + " ~ " + endDate);
        }
    }

    public static LocalDate todayAt(Instant now) {
        return now.atZone(KST).toLocalDate();
    }

    // day 00:00 KST
    public static Instant startOf(LocalDate day) {
        return day.atStartOfDay(KST).toInstant();
    }

    // day+1 00:00 KST (배타)
    public static Instant endOf(LocalDate day) {
        return startOf(day.plusDays(1));
    }

    public LeagueStatus statusAt(Instant now) {
        if (lifecycle == LeagueLifecycle.CANCELED) {
            return LeagueStatus.CANCELED;
        }
        if (lifecycle == LeagueLifecycle.PREPARING) {
            // 마감까지 생성이 안 끝났으면 취소로 본다(지연 판정)
            return now.isBefore(preparationDeadline()) ? LeagueStatus.PREPARING : LeagueStatus.CANCELED;
        }
        if (now.isBefore(startsAt)) {
            return LeagueStatus.UPCOMING;
        }
        if (now.isBefore(endsAt)) {
            return LeagueStatus.RUNNING;
        }
        return LeagueStatus.ENDED;
    }

    // 생성 마감: 예약 시작은 시작 시각, 바로 시작은 종료 1시간 전.
    private Instant preparationDeadline() {
        return startNow ? endsAt.minus(START_NOW_CUTOFF) : startsAt;
    }

    // 응답에 싣는 시작 시각. 바로 시작 리그는 생성 성공(READY)으로 확정되기 전엔 null.
    public Instant confirmedStartsAt() {
        return startNow && lifecycle != LeagueLifecycle.READY ? null : startsAt;
    }

    public boolean isRunningAt(Instant now) {
        return statusAt(now) == LeagueStatus.RUNNING;
    }

    // 동시 개설 제한에 세는 상태: PREPARING·UPCOMING·RUNNING
    public boolean isActiveAt(Instant now) {
        LeagueStatus status = statusAt(now);
        return status == LeagueStatus.PREPARING || status == LeagueStatus.UPCOMING || status == LeagueStatus.RUNNING;
    }

    // 참가 가능 상태: 시작 전(PREPARING·UPCOMING). 사용자 리그는 진행 중(RUNNING)에도(v3.1) — 늦게 와도 남은 기간에 전체 문제를 푼다.
    public boolean isJoinableStatusAt(Instant now) {
        LeagueStatus status = statusAt(now);
        return status == LeagueStatus.PREPARING || status == LeagueStatus.UPCOMING
                || (!official && status == LeagueStatus.RUNNING);
    }

    // 기존 문제집(복사본)으로 연 사용자 리그 — 생성 잡이 없다. 취소 시 사본을 돌려주지 않고 지우는 분기에 쓴다.
    public boolean isOpenedFromFolder() {
        return !official && generationJobId == null;
    }

    // 사용자 리그 개설자. 운영 리그는 개설자(관리자)가 있어도 "개설자" 권한(취소·초대 코드)을 갖지 않는다.
    public boolean isCreatedBy(String memberId) {
        return !official && creatorMemberId.equals(memberId);
    }

    /**
     * 목록 노출(리그 v3). 종료 리그는 호출부가 종료 후 가져가기 기간 안의 것만 넘긴다.
     * CANCELED 제외 · ENDED 는 참가자만 · PREPARING 은 개설자만 · 시작 전/진행 중은 PUBLIC 이면 모두, CODE 면 참가자·개설자만.
     */
    public boolean isListedFor(String memberId, boolean joined, Instant now) {
        return switch (statusAt(now)) {
            case CANCELED -> false;
            case ENDED -> joined;
            case PREPARING -> isCreatedBy(memberId);
            case UPCOMING, RUNNING -> joinMode == LeagueJoinMode.PUBLIC || joined || isCreatedBy(memberId);
        };
    }

    /**
     * 생성 잡 성공. 아직 PREPARING(마감 전)이면 READY 가 되고 true — 바로 시작이면 성공 시각이 시작 시각이 된다(곧바로 RUNNING).
     * 이미 취소됐거나 마감(예약 시작 = 시작 시각, 바로 시작 = 종료 1시간 전)이 지났으면 CANCELED 로 확정하고 false —
     * 그 폴더는 호출부가 일반 문제집으로 돌려준다. 어느 쪽이든 폴더를 기록한다.
     */
    public boolean completePreparation(String folderId, Instant now) {
        this.folderId = folderId;
        if (statusAt(now) == LeagueStatus.PREPARING) {
            if (startNow) {
                // starts_at 은 초 단위 컬럼 — 저장 시 반올림으로 성공 시각보다 뒤가 되지 않게 초 단위로 버린다
                this.startsAt = now.truncatedTo(ChronoUnit.SECONDS);
            }
            this.lifecycle = LeagueLifecycle.READY;
            return true;
        }
        this.lifecycle = LeagueLifecycle.CANCELED;
        return false;
    }

    // 생성 잡 실패 → 취소(이미 끝난 상태면 그대로)
    public void failPreparation() {
        if (lifecycle == LeagueLifecycle.PREPARING) {
            this.lifecycle = LeagueLifecycle.CANCELED;
        }
    }

    // 개설자 취소: 시작 전(PREPARING·UPCOMING)만. 이미 취소된 리그는 그대로(멱등).
    public void cancelBy(String memberId, Instant now) {
        if (!isCreatedBy(memberId)) {
            throw new LeagueNotCreatorException(id);
        }
        LeagueStatus status = statusAt(now);
        if (status != LeagueStatus.CANCELED && status != LeagueStatus.PREPARING && status != LeagueStatus.UPCOMING) {
            throw new LeagueAlreadyStartedException(id);
        }
        this.lifecycle = LeagueLifecycle.CANCELED;
    }

    // 퀴즈 가져가기 마감 = 종료 + importDays
    public Instant importDeadline(int importDays) {
        return endsAt.plus(Duration.ofDays(importDays));
    }

    // 기존 문제집으로 연 리그의 개설자 — 원본 문제집이 이미 내 것이라 가져가기 대상이 아니다.
    public boolean ownsOriginalFolder(String memberId) {
        return isOpenedFromFolder() && isCreatedBy(memberId);
    }

    // 퀴즈 가져가기 가능: 참가자 && ENDED && 마감 전 && 원본 소유자(폴더로 연 리그의 개설자)가 아님
    public boolean isImportableBy(String memberId, boolean joined, Instant now, int importDays) {
        return joined && !ownsOriginalFolder(memberId) && statusAt(now) == LeagueStatus.ENDED
                && now.isBefore(importDeadline(importDays));
    }
}
