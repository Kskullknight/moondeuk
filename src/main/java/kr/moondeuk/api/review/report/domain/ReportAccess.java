package kr.moondeuk.api.review.report.domain;

// 리포트 상세 접근 수준(DEV-671) — FULL = 전체 공개, TEASER = 무료 회원의 계정 첫 리포트가 아님(폴더명·회독 번호·기간만)
public enum ReportAccess {
    FULL, TEASER
}
