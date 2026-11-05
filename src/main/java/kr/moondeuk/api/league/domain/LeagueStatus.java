package kr.moondeuk.api.league.domain;

// 리그 상태(파생). 저장하는 건 lifecycle(PREPARING·READY·CANCELED)뿐이고, READY 는 starts_at·ends_at 으로
// UPCOMING·RUNNING·ENDED 를 파생한다. PREPARING 인 채로 시작 시각이 지나면 CANCELED 로 본다(리그 v3 지연 판정).
public enum LeagueStatus {
    PREPARING,
    UPCOMING,
    RUNNING,
    ENDED,
    CANCELED
}
