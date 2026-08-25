package kr.moondeuk.api.review.workbench.domain;

// FAILED는 파이프라인 실패가 아니라 실행 자체(오케스트레이션·지표 계산)의 실패 — 파이프라인 실패는 outcomes에 격리된다
public enum RunStatus {
    RUNNING, COMPLETED, FAILED
}
