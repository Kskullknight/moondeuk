package kr.moondeuk.api.review.quiz.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.quiz.api.dto.CreateQuizRequest;
import kr.moondeuk.api.review.quiz.api.dto.QuizResponse;
import kr.moondeuk.api.review.quiz.api.dto.QuizzesResponse;
import kr.moondeuk.api.review.quiz.api.dto.UpdateQuizRequest;
import org.springframework.security.oauth2.jwt.Jwt;

// Swagger 문서 전용 인터페이스 — HTTP 매핑·바인딩은 구현체(QuizController)가 담당한다
@Tag(name = "퀴즈", description = "폴더 내 퀴즈 조회·수정·삭제")
public interface QuizApi {

    @Operation(summary = "폴더 내 퀴즈 목록 조회", description = "폴더 정보와 폴더에 속한 퀴즈 목록을 반환한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "퀴즈 목록 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 폴더"),
            @ApiResponse(responseCode = "404", description = "폴더를 찾을 수 없음")
    })
    QuizzesResponse quizzes(Jwt jwt,
                            @Parameter(description = "퀴즈 폴더 ID", required = true) String folderId);

    @Operation(summary = "퀴즈 단건 조회",
            description = "폴더에 속한 퀴즈 하나를 반환한다. 삭제된 퀴즈는 조회되지 않는다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "퀴즈 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 폴더"),
            @ApiResponse(responseCode = "404", description = "폴더 또는 퀴즈를 찾을 수 없음")
    })
    QuizResponse quiz(Jwt jwt,
                      @Parameter(description = "퀴즈 폴더 ID", required = true) String folderId,
                      @Parameter(description = "퀴즈 ID", required = true) String quizId);

    @Operation(summary = "퀴즈 수동 추가",
            description = "폴더에 질문/정답을 직접 입력해 퀴즈를 추가한다. 추가 즉시 복습 카드가 생성되어 복습 대상이 된다.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "추가된 퀴즈 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "빈 질문/정답"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 폴더"),
            @ApiResponse(responseCode = "404", description = "폴더를 찾을 수 없음")
    })
    QuizResponse add(Jwt jwt,
                     @Parameter(description = "퀴즈 폴더 ID", required = true) String folderId,
                     CreateQuizRequest request);

    @Operation(summary = "퀴즈 수정", description = "퀴즈의 질문/정답을 부분 수정한다. 포함된 필드만 변경된다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "수정된 퀴즈 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "수정할 필드 없음 또는 빈 질문/정답"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 폴더"),
            @ApiResponse(responseCode = "404", description = "폴더 또는 퀴즈를 찾을 수 없음")
    })
    QuizResponse edit(Jwt jwt,
                      @Parameter(description = "퀴즈 폴더 ID", required = true) String folderId,
                      @Parameter(description = "퀴즈 ID", required = true) String quizId,
                      UpdateQuizRequest request);

    @Operation(summary = "퀴즈 삭제", description = "폴더에서 퀴즈를 삭제한다. (soft-delete — 복습 이력 보존)")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "삭제 완료"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 폴더"),
            @ApiResponse(responseCode = "404", description = "폴더 또는 퀴즈를 찾을 수 없음")
    })
    void delete(Jwt jwt,
                @Parameter(description = "퀴즈 폴더 ID", required = true) String folderId,
                @Parameter(description = "퀴즈 ID", required = true) String quizId);
}
