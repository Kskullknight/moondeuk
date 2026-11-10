package kr.moondeuk.api.league.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import kr.moondeuk.api.league.exception.LeagueCreateLimitException;
import kr.moondeuk.api.league.exception.LeagueInvalidPeriodException;

/**
 * 사용자 리그 개설 규칙(리그 v3.1). 시각은 분 단위로 받는다(초·밀리초는 버린 뒤 검사).
 * 예약 시작: now < startsAt ≤ now + startMaxDays일, minDurationMinutes분 ≤ endsAt − startsAt ≤ maxDays일.
 * 바로 시작: now + minDurationMinutes분 ≤ endsAt ≤ now + maxDays일(startsAt 무시).
 * 동시 개설 = 내가 연 리그 중 PREPARING·UPCOMING·RUNNING 이 maxActive 개면 더 못 연다.
 */
public record MemberLeagueRules(int startMaxDays, int maxDays, int minDurationMinutes, int maxActive) {

    // 검사를 통과한 분 단위 시각. 바로 시작이면 startsAt = null.
    public record Period(Instant startsAt, Instant endsAt) {
    }

    public Period validatePeriod(boolean startNow, Instant startsAt, Instant endsAt, Instant now) {
        if (endsAt == null) {
            throw new LeagueInvalidPeriodException("종료 시각이 없습니다.");
        }
        Instant end = endsAt.truncatedTo(ChronoUnit.MINUTES);
        Duration min = Duration.ofMinutes(minDurationMinutes);
        Duration max = Duration.ofDays(maxDays);
        if (startNow) {
            if (end.isBefore(now.plus(min)) || end.isAfter(now.plus(max))) {
                throw new LeagueInvalidPeriodException("바로 시작 리그의 종료는 지금부터 " + minDurationMinutes + "분 ~ "
                        + maxDays + "일 안이어야 합니다: " + end);
            }
            return new Period(null, end);
        }
        if (startsAt == null) {
            throw new LeagueInvalidPeriodException("시작 시각이 없습니다.");
        }
        Instant start = startsAt.truncatedTo(ChronoUnit.MINUTES);
        if (!start.isAfter(now)) {
            throw new LeagueInvalidPeriodException("시작은 지금 이후여야 합니다: " + start);
        }
        if (start.isAfter(now.plus(Duration.ofDays(startMaxDays)))) {
            throw new LeagueInvalidPeriodException("시작은 " + startMaxDays + "일 안이어야 합니다: " + start);
        }
        Duration length = Duration.between(start, end);
        if (length.compareTo(min) < 0 || length.compareTo(max) > 0) {
            throw new LeagueInvalidPeriodException("리그 기간은 " + minDurationMinutes + "분 ~ " + maxDays + "일입니다: "
                    + start + " ~ " + end);
        }
        return new Period(start, end);
    }

    // created = 내가 연 사용자 리그(취소·종료가 섞여 있어도 된다 — 상태로 다시 거른다)
    public void checkActiveLimit(List<League> created, Instant now) {
        long active = created.stream().filter(league -> league.isActiveAt(now)).count();
        if (active >= maxActive) {
            throw new LeagueCreateLimitException(maxActive);
        }
    }
}
