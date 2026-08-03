package kr.moondeuk.api.review.quiz.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.quiz.application.dto.FolderQuizzes;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;

import java.util.List;

@Schema(description = "폴더 내 퀴즈 목록 응답")
public record QuizzesResponse(
        @Schema(description = "폴더 ID") String folderId,
        @Schema(description = "폴더 이름") String name,
        @Schema(description = "퀴즈 목록") List<QuizResponse> quizzes) {

    public static QuizzesResponse from(FolderQuizzes folderQuizzes) {
        QuizFolder folder = folderQuizzes.folder();
        List<QuizResponse> quizzes = folderQuizzes.quizzes().stream()
                .map(QuizResponse::from)
                .toList();
        return new QuizzesResponse(folder.getId(), folder.getName(), quizzes);
    }
}
