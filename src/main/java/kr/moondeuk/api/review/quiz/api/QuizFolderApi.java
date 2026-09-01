package kr.moondeuk.api.review.quiz.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.quiz.api.dto.QuizFolderResponse;
import kr.moondeuk.api.review.quiz.api.dto.QuizFoldersResponse;
import kr.moondeuk.api.review.quiz.api.dto.UpdateQuizFolderRequest;
import org.springframework.security.oauth2.jwt.Jwt;

// Swagger 문서 전용 인터페이스 — HTTP 매핑·바인딩은 구현체(QuizFolderController)가 담당한다
@Tag(name = "퀴즈 폴더", description = "퀴즈 폴더 수정·삭제")
public interface QuizFolderApi {

    @Operation(summary = "내 폴더 목록 조회",
            description = "회원의 퀴즈 폴더 목록을 최근 수정순으로 반환한다. 삭제된 폴더는 제외되며, 홈 화면 표시와 모의고사 폴더 선택에 사용한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "폴더 목록 반환", useReturnTypeSchema = true)
    })
    QuizFoldersResponse list(Jwt jwt);

    @Operation(summary = "폴더 단건 조회",
            description = "퀴즈 폴더 하나의 요약(목록 항목과 동일 스키마)을 반환한다. "
                    + "진척도 집계를 해당 폴더 범위로만 수행해 목록 조회보다 가볍다. (DEV-401)")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "폴더 요약 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 폴더"),
            @ApiResponse(responseCode = "404", description = "폴더를 찾을 수 없음")
    })
    QuizFoldersResponse.QuizFolderSummaryResponse get(Jwt jwt,
            @Parameter(description = "퀴즈 폴더 ID", required = true) String folderId);

    @Operation(summary = "폴더 수정 (이름·활성 상태)",
            description = "퀴즈 폴더를 부분 수정한다. 포함된 필드만 변경되며, "
                    + "active 변경은 하위 퀴즈 전체에 전파되어 복습 대기열 포함/제외를 일괄 처리한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "수정된 폴더 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "수정할 필드 없음 또는 빈 폴더 이름"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 폴더"),
            @ApiResponse(responseCode = "404", description = "폴더를 찾을 수 없음")
    })
    QuizFolderResponse update(Jwt jwt,
                              @Parameter(description = "퀴즈 폴더 ID", required = true) String folderId,
                              UpdateQuizFolderRequest request);

    @Operation(summary = "폴더 삭제",
            description = "폴더와 포함된 퀴즈 전체를 삭제한다. (soft-delete — 복습 이력 보존, 복습 대기열에서 제외)")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "삭제 완료"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 폴더"),
            @ApiResponse(responseCode = "404", description = "폴더를 찾을 수 없음")
    })
    void delete(Jwt jwt,
                @Parameter(description = "퀴즈 폴더 ID", required = true) String folderId);
}
