package kr.moondeuk.api.review.report.domain;

import java.time.Instant;
import java.util.Optional;

// 무료 회원의 리포트 1회 체험 기록 — 회원당 1건.
public interface ReportFreeTrialRepository {

    /** 체험에 쓴 리포트 ID. 아직 안 썼으면 empty. */
    Optional<String> findReportId(String memberId);

    /**
     * 체험 기록을 남긴다. 이미 기록이 있으면 아무것도 바꾸지 않는다(회원당 1행 — 동시 요청 중 하나만 남는다).
     * @return 이번 호출이 기록했으면 true
     */
    boolean claim(String memberId, String reportId, Instant now);

    /** 무료 1회 재생성을 이미 썼는가(regenerated_at IS NOT NULL, DEV-634). 체험 기록이 없으면 false. */
    boolean regenerationUsed(String memberId);

    /** 재생성 성공 시각 기록 — 성공했을 때만 호출한다. */
    void markRegenerated(String memberId, Instant now);

    void deleteByMemberId(String memberId);
}
