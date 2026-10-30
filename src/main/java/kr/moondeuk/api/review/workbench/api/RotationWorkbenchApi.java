package kr.moondeuk.api.review.workbench.api;

import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.workbench.api.dto.RotationDefaultsResponse;
import kr.moondeuk.api.review.workbench.api.dto.RotationRunResponse;
import kr.moondeuk.api.review.workbench.api.dto.RotationRunStartedResponse;
import kr.moondeuk.api.review.workbench.api.dto.StartRotationRunRequest;

// Swagger 문서 전용 인터페이스 — HTTP 매핑·바인딩은 구현체(RotationWorkbenchController)가 담당한다
@Tag(name = "개발자 API — 회전 판정(실험)",
        description = "PDF 쪽을 렌더해 시계 0·90·180·270 으로 돌린 시험을 만들고 OpenAI Decisions API(choice)로 방향을 판정한다. "
                + "절대 판정(이미지 1장 → 보정각)과 4방향 비교(이미지 4장 → 정방향 칸) 두 방식, 정답률·선택지별 확률·혼동표·문턱별 커버리지. "
                + "CORRECT 모드는 원본 쪽마다 4방향 비교 1회로 판정해 문턱 이상인 쪽만 /Rotate 를 고친 보정 PDF 를 만든다. 전사·생성 없음.")
public interface RotationWorkbenchApi {

    @Operation(summary = "기본값 조회", description = "옵션·입력 문구·질문 지시 기본값, 기본 모델, 쪽 수 상한.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "기본값", useReturnTypeSchema = true)
    })
    RotationDefaultsResponse defaults(Jwt jwt);

    @Operation(summary = "회전 판정 실행 시작",
            description = "pdf·ppt·pptx 파일의 쪽 범위(최대 40쪽)를 렌더해 쪽마다 방식별 4회 판정한다(실 과금). 즉시 runId 를 돌려주고 "
                    + "결과는 조회 API 로 폴링한다. 완료·실패 시 서버 파일(app.workbench.output-dir/rotation-<runId>.json)에도 남는다.")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "실행 시작", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "fileId 누락, 지원 외 형식, 옵션 범위 오류(쪽 범위·보정각·장변 px·detail)"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 파일"),
            @ApiResponse(responseCode = "404", description = "파일을 찾을 수 없음")
    })
    RotationRunStartedResponse start(Jwt jwt, StartRotationRunRequest request);

    @Operation(summary = "회전 판정 실행 조회",
            description = "설정, 렌더한 쪽(미리보기·/Rotate), 시험별 판정(정답·선택·확률·확신도·토큰·시간), 방식별 요약. "
                    + "RUNNING 동안은 끝난 시험까지만 채워진다. 서버 재기동 후에는 파일에서 되살린다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "실행 상태와 결과", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 실행"),
            @ApiResponse(responseCode = "404", description = "실행을 찾을 수 없음")
    })
    RotationRunResponse get(Jwt jwt, @Parameter(description = "실행 ID", required = true) String runId);

    @Operation(summary = "렌더한 쪽 이미지",
            description = "판정에 쓴 원본 방향 쪽 이미지(JPEG, 장변 longEdgePx). 콘솔 전후 비교의 '보정 전'이고 '보정 후'는 이 이미지를 판정 각도만큼 돌려 그린다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "image/jpeg"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 실행"),
            @ApiResponse(responseCode = "404", description = "실행 또는 쪽 이미지 없음(범위 밖·렌더 전)")
    })
    ResponseEntity<byte[]> pageImage(Jwt jwt, @Parameter(description = "실행 ID", required = true) String runId,
                                     @Parameter(description = "쪽 번호(1-base)", required = true) int page);

    @Operation(summary = "원본 PDF", description = "실행 대상 파일 원본(application/pdf, inline). 콘솔 PDF 전후 비교의 왼쪽 칸.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "application/pdf"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 실행"),
            @ApiResponse(responseCode = "404", description = "실행 또는 파일 없음")
    })
    ResponseEntity<byte[]> originalPdf(Jwt jwt, @Parameter(description = "실행 ID", required = true) String runId);

    @Operation(summary = "자동 보정 PDF",
            description = "CORRECT 모드 결과 — 적용된 쪽만 /Rotate 를 고친 원본(재렌더 없음, application/pdf, inline). 콘솔 PDF 전후 비교의 오른쪽 칸.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "application/pdf"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 실행"),
            @ApiResponse(responseCode = "404", description = "실행 없음, EVALUATE 실행, 또는 아직 진행 중")
    })
    ResponseEntity<byte[]> correctedPdf(Jwt jwt, @Parameter(description = "실행 ID", required = true) String runId);
}
