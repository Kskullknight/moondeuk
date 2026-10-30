package kr.moondeuk.api.review.report.domain;

// 리포트 상세의 "약점 재생성" 버튼 상태(DEV-634).
// UNAVAILABLE=버튼 숨김, PREMIUM=프리미엄 가능, FREE_TRIAL=무료 1회 가능, LOCKED=잠김(프리미엄 유도).
public enum RegenerateStatus {
    UNAVAILABLE, PREMIUM, FREE_TRIAL, LOCKED
}
