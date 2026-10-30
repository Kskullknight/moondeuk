package kr.moondeuk.api.review.report.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

// 리포트 상세(DEV-631) — 저장된 payload 없이 열 때 기간 내 풀이를 집계한 결과.
// access=TEASER(DEV-671)면 상단(기간·정답률·직전 회독)만 — habit 은 null, topics·quizResults 는 빈 배열.
// trialAvailable 이면 무료 1회 체험(POST .../{reportId}/free-trial)으로 이 리포트를 열 수 있다.
public record FolderReportDetailResponse(
        String reportId,
        String folderId,
        String folderName,
        int cycleNo,
        Instant periodStart,
        Instant completedAt,
        Instant readAt,
        @Schema(description = "리포트 접근 수준. FULL=전체 공개(프리미엄 또는 무료 체험한 리포트), TEASER=무료 회원의 그 밖의 리포트"
                + " — habit 은 null, topics·quizResults 는 빈 배열(정답률·직전 회독·기간은 그대로)")
        String access,
        @Schema(description = "TEASER 이고 무료 1회 체험을 아직 안 썼다 — 앱은 '프리미엄으로 열기' 대신 '무료로 1회 체험하기'를 보인다."
                + " FULL 이면 항상 false")
        boolean trialAvailable,
        int totalCount,
        int correctCount,
        @Schema(description = "습관 지표. TEASER 면 null")
        Habit habit,
        List<TopicStat> topics,
        List<QuizResult> quizResults,
        PreviousCycle previous,
        @Schema(description = "약점 재생성 버튼 상태. UNAVAILABLE=숨김(최신 리포트 아님·이미 재생성·약점 없음),"
                + " PREMIUM=프리미엄 가능, FREE_TRIAL=무료 1회 가능, LOCKED=잠김(프리미엄 유도)")
        String regenerate,
        @Schema(description = "진행 중인 재생성 잡 ID. 없으면 null — 앱이 재진입 시 이어서 폴링한다", nullable = true)
        String regenerationJobId) {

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
                             String selectedChoice, boolean correct, String evidenceSentence,
                             @Schema(description = "근거가 있는 쪽수(오름차순, DEV-676). null=쪽 정보 없는 퀴즈(DEV-628 이전),"
                                     + " []=쪽 개념 없는 자료(md·txt·노션), [3,4]=3·4쪽", nullable = true)
                             List<Integer> evidencePages,
                             @Schema(description = "문항의 출처 파일 이름. 없으면 null", nullable = true)
                             String sourceName) {
    }

    @Schema(description = "직전 회독 요약 — 히어로 델타 계산용, 첫 회독은 null")
    public record PreviousCycle(int cycleNo, int totalCount, int correctCount) {
    }
}
