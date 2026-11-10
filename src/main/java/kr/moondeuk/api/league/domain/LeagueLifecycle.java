package kr.moondeuk.api.league.domain;

// 리그 생애(저장값, 리그 v3). 사용자 리그는 PREPARING 으로 생겨 생성 잡 성공 시 READY, 실패·취소 시 CANCELED.
// 운영 리그는 처음부터 READY.
public enum LeagueLifecycle {
    PREPARING,
    READY,
    CANCELED
}
