package kr.moondeuk.api.review.quiz.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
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
            @Schema(description = "마지막 수정 시각") Instant updatedAt) {

        public static QuizFolderSummaryResponse from(FolderSummary summary) {
            QuizFolder folder = summary.folder();
            int quizCount = folder.getQuizzes().size();
            int progress = quizCount == 0 ? 0
                    : Math.min(100, (int) Math.round(summary.progressSum() * 100.0 / quizCount));
            return new QuizFolderSummaryResponse(folder.getId(), folder.getName(),
                    folder.isActive(), quizCount, progress, folder.isExample(), folder.getUpdatedAt());
        }
    }
}
