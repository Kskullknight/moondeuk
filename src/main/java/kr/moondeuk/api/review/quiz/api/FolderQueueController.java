package kr.moondeuk.api.review.quiz.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.quiz.api.dto.FolderQueueResponse;
import kr.moondeuk.api.review.quiz.application.FolderQueueService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "폴더 큐", description = "폴더 단위 잠금화면 기본 큐 조회")
@RestController
@RequestMapping("/api/reviews/folders")
@RequiredArgsConstructor
public class FolderQueueController {

    private final FolderQueueService folderQueueService;

    @Operation(summary = "폴더 큐 조회",
            description = "폴더 한 곳의 활성 퀴즈 전부를 퀴즈 id 오름차순으로 반환한다. 앱은 응답을 잠금화면 기본 큐에 넣는다. "
                    + "복습 주기(FSRS)와 무관하며 상한이 없다. 비활성 폴더는 빈 목록을 준다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "폴더의 활성 퀴즈 목록", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "403", description = "남의 폴더"),
            @ApiResponse(responseCode = "404", description = "없거나 삭제된 폴더")
    })
    @GetMapping("/{folderId}/queue")
    public FolderQueueResponse queue(@AuthenticationPrincipal Jwt jwt,
                                     @Parameter(description = "퀴즈 폴더 ID", required = true)
                                     @PathVariable String folderId) {
        return FolderQueueResponse.from(folderQueueService.queue(jwt.getSubject(), folderId));
    }
}
