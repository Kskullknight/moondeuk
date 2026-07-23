package kr.moondeuk.api.review.quiz.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;

import java.time.Instant;

@Schema(description = "퀴즈 폴더 단건 응답")
public record QuizFolderResponse(
        @Schema(description = "폴더 ID") String folderId,
        @Schema(description = "폴더 이름") String name,
        @Schema(description = "활성 여부") boolean active,
        @Schema(description = "마지막 수정 시각") Instant updatedAt) {

    public static QuizFolderResponse from(QuizFolder folder) {
        return new QuizFolderResponse(folder.getId(), folder.getName(),
                folder.isActive(), folder.getUpdatedAt());
    }
}
