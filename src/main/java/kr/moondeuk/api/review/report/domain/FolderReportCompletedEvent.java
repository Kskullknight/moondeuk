package kr.moondeuk.api.review.report.domain;

// 회독 완료 사건(DEV-632) — 완료 전이(completed_at NULL → 값)에 성공한 호출만 한 번 발행한다.
// 리포트 푸시가 듣고, 학부모 알림도 같은 사건에 리스너를 붙이면 된다.
public record FolderReportCompletedEvent(String reportId, String folderId, int cycleNo) {
}
