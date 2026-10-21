package kr.moondeuk.api.review.workbench.api;

import java.util.List;

import org.springframework.security.oauth2.jwt.Jwt;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.workbench.api.dto.StagedRunStartedResponse;
import kr.moondeuk.api.review.workbench.api.dto.StartTrackCompareRequest;
import kr.moondeuk.api.review.workbench.api.dto.TrackCompareRunListItem;
import kr.moondeuk.api.review.workbench.api.dto.TrackCompareRunResponse;

// Swagger 문서 전용 인터페이스 — HTTP 매핑·바인딩은 구현체(TrackCompareController)가 담당한다
@Tag(name = "개발자 API — 트랙 비교(실험, DEV-630)",
        description = "파일 하나를 운영 단계 기본값으로 전사·문장 청킹하고, 청크마다 트랙 라우터 off(현행)·on(트랙) 결과를 나란히 돌려준다. "
                + "분류된 트랙·사유, 양쪽 개념·문항을 비교하는 용도. 전사·청킹은 파일·설정별로 캐시한다.")
public interface TrackCompareApi {

    @Operation(summary = "트랙 비교 시작",
            description = "즉시 runId 를 돌려주고 결과는 조회 API 로 폴링한다. 같은 파일·같은 전사/청킹 설정이면 캐시를 쓴다(noCache=true 면 다시 만든다). "
                    + "청크당 개념·생성·필터를 두 번 돌리므로 LLM 비용이 단계 실행의 약 2배다.")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "실행 시작", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "fileId 누락"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 파일"),
            @ApiResponse(responseCode = "404", description = "파일을 찾을 수 없음")
    })
    StagedRunStartedResponse start(Jwt jwt, StartTrackCompareRequest request);

    @Operation(summary = "트랙 비교 조회", description = "RUNNING 동안은 끝난 청크까지만 채워진다. 서버 재기동 후에는 파일에서 되살린다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "실행 상태와 결과", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 실행"),
            @ApiResponse(responseCode = "404", description = "실행을 찾을 수 없음")
    })
    TrackCompareRunResponse get(Jwt jwt, @Parameter(description = "실행 ID", required = true) String runId);

    @Operation(summary = "트랙 비교 목록", description = "본인 실행 최신순 최대 50개(진행 중 포함)")
    @ApiResponse(responseCode = "200", description = "실행 목록", useReturnTypeSchema = true)
    List<TrackCompareRunListItem> list(Jwt jwt);
}
