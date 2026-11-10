package kr.moondeuk.api.review.quiz.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.quiz.application.dto.FolderCycleProgress;
import kr.moondeuk.api.review.quiz.application.dto.FolderSummary;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;

import java.time.Instant;
import java.util.List;

@Schema(description = "내 퀴즈 폴더 목록 응답 — 최근 수정순")
public record QuizFoldersResponse(
        @Schema(description = "폴더 목록") List<QuizFolderSummaryResponse> folders) {

    public static QuizFoldersResponse from(List<FolderSummary> summaries) {
        return new QuizFoldersResponse(summaries.stream()
                .map(QuizFolderSummaryResponse::from)
                .toList());
    }

    @Schema(description = "폴더 요약")
    public record QuizFolderSummaryResponse(
            @Schema(description = "폴더 ID") String folderId,
            @Schema(description = "폴더 이름") String name,
            @Schema(description = "활성 여부") boolean active,
            @Schema(description = "폴더 내 퀴즈 수") int quizCount,
            @Schema(description = "진척도(0~100) — 최고 안정성(max_stability) 기준: 일주일 뒤에도 90% 이상 확률로 기억나는 상태(S ≥ 7)에 도달한 적 있는 퀴즈의 부분 점수 평균. AGAIN 을 받아도 내려가지 않는 단조 증가 값(DEV-412)") int progress,
            @Schema(description = "가입 시 시드된 예시 폴더 여부 — 클라이언트는 잠금화면 큐에서만 제외(DEV-394)") boolean example,
            @Schema(description = "마지막 수정 시각") Instant updatedAt,
            @Schema(description = "현재 회독 번호(1부터, DEV-682) — 진행 중 회독이 있으면 그 번호, 없으면 마지막 완료 회독 + 1, 리포트가 없으면 1") int cycleNo,
            @Schema(description = "이번 회독에 푼 서로 다른 퀴즈 수(DEV-682) — 회독 완료 판정과 같은 창(직전 회독 완료·재생성 이후)의 회독 풀이만, 삭제된 퀴즈 제외. quizCount 에 도달하면 회독 완료") int cycleSolvedCount,
            @Schema(description = "마지막 풀이 시각(DEV-682) — 회독 풀이·복습 채점 중 가장 최근. 푼 적 없으면 null", nullable = true) Instant lastSolvedAt,
            @Schema(description = "퀴즈를 만드는 중인 폴더(DEV-694) — 문항이 묶음마다 늘어난다. 이 동안 폴더·문항 편집은 409 FOLDER_GENERATING") boolean generating,
            @Schema(description = "만드는 중인 잡 ID(DEV-694) — GET /api/reviews/jobs/{jobId} 로 진행률을 본다. 생성 중이 아니면 null", nullable = true) String generationJobId) {

        public static QuizFolderSummaryResponse from(FolderSummary summary) {
            QuizFolder folder = summary.folder();
            int quizCount = folder.getQuizzes().size();
            int progress = quizCount == 0 ? 0
                    : Math.min(100, (int) Math.round(summary.progressSum() * 100.0 / quizCount));
            FolderCycleProgress cycle = summary.cycle();
            return new QuizFolderSummaryResponse(folder.getId(), folder.getName(),
                    folder.isActive(), quizCount, progress, folder.isExample(), folder.getUpdatedAt(),
                    cycle.cycleNo(), cycle.cycleSolvedCount(), cycle.lastSolvedAt(), folder.isGenerating(),
                    folder.getGeneratingJobId());
        }
    }
}
