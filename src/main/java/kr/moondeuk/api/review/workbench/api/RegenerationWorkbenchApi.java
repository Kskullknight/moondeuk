package kr.moondeuk.api.review.workbench.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.workbench.api.dto.RegenFolderResponse;
import org.springframework.security.oauth2.jwt.Jwt;

// Swagger 문서 전용 인터페이스 — HTTP 매핑·바인딩은 구현체(RegenerationWorkbenchController)가 담당한다
@Tag(name = "재생성 워크벤치(실험)", description = "약점 기반 퀴즈 재생성(DEV-634)을 워크벤치에서 반복 검증하기 위한 dev 전용 조회")
public interface RegenerationWorkbenchApi {

	@Operation(summary = "폴더 상태 + 활성 퀴즈·개념 조회",
			description = "삭제되지 않은 퀴즈를 주제 제목·개념 이름과 함께 돌려준다(개념 없는 문항은 null). "
					+ "folder 에는 마지막 재생성 시각, 진행 중 재생성 잡, 완료되지 않은 회독(cycleNo·periodStart)이 실린다. "
					+ "운영 퀴즈 조회 API 에는 없는 topic/concept 를 노출하므로 app.dev-api.enabled 일 때만 뜬다.")
	@ApiResponses({
			@ApiResponse(responseCode = "200", description = "조회 성공", useReturnTypeSchema = true),
			@ApiResponse(responseCode = "403", description = "본인 소유가 아닌 폴더"),
			@ApiResponse(responseCode = "404", description = "폴더를 찾을 수 없음")
	})
	RegenFolderResponse folder(Jwt jwt, @Parameter(description = "폴더 ID") String folderId);
}
