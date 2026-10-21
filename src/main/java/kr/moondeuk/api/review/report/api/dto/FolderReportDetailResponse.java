package kr.moondeuk.api.review.report.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

// 리포트 상세(DEV-631) — 저장된 payload 없이 열 때 기간 내 풀이를 집계한 결과.
// access는 프리미엄 게이트 자리(DEV-634) — 지금은 전원 FULL, 마스킹 도입 시 TEASER가 추가된다.
public record FolderReportDetailResponse(
        String reportId,
        String folderId,
        String folderName,
        int cycleNo,
        Instant periodStart,
        Instant completedAt,
        Instant readAt,
        @Schema(description = "리포트 접근 수준. FULL=전체 공개, TEASER=무료 마스킹(DEV-634 예정)")
        String access,
        int totalCount,
        int correctCount,
        Habit habit,
        List<TopicStat> topics,
        List<QuizResult> quizResults,
        PreviousCycle previous) {

    @Schema(description = "습관 지표 — 회독 기간(KST 날짜) 중 이 폴더를 풀었던 날 수."
            + " days는 기간의 모든 날짜(안 푼 날은 0)와 그날의 회독 풀이 수")
    public record Habit(int solvedDays, int periodDays, List<Day> days) {
    }

    @Schema(description = "회독 기간 하루 — date는 KST 날짜(yyyy-MM-dd), solvedCount는 그날 회독 풀이 수(재풀이 포함)")
    public record Day(LocalDate date, int solvedCount) {
    }

    @Schema(description = "주제별 정답률(정답률 낮은 순). prev*는 직전 회독 수치, 첫 회독은 null")
    public record TopicStat(String topicId, String title, int totalCount, int correctCount,
                            Integer prevTotalCount, Integer prevCorrectCount) {
    }

    @Schema(description = "기간 내 풀린 퀴즈별 시험지 리뷰 카드 재료 — 전체 포함, correct로 정오답 구분"
            + " (주제 상세의 전체/틀린 탭용)")
    public record QuizResult(String topicId, String conceptId, String name, String definition,
                             String quizId, String question, List<String> choices, int answerNumber,
                             String selectedChoice, boolean correct, String evidenceSentence) {
    }

    @Schema(description = "직전 회독 요약 — 히어로 델타 계산용, 첫 회독은 null")
    public record PreviousCycle(int cycleNo, int totalCount, int correctCount) {
    }
}
