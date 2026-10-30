package kr.moondeuk.api.review.workbench.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.workbench.api.dto.StagedDefaultsResponse;
import kr.moondeuk.api.review.workbench.api.dto.StagedRunResponse;
import kr.moondeuk.api.review.workbench.api.dto.StagedRunStartedResponse;
import kr.moondeuk.api.review.workbench.api.dto.StartStagedRunRequest;
import org.springframework.security.oauth2.jwt.Jwt;

// Swagger 문서 전용 인터페이스 — HTTP 매핑·바인딩은 구현체(StagedPipelineController)가 담당한다
@Tag(name = "개발자 API — 단계 파이프라인(실험)",
        description = "PDF 를 창 전사 → 전사본 1개 → 문장 임계 청킹 → 청크별 (개념 추출 → 개념당 N문항 생성 → LLM 필터) 병렬 → "
                + "통과 문항 합산. 프롬프트 6종·단계별 모델·창·청킹 옵션을 요청 단위로 바꾸고 단계별 산출물을 그대로 돌려준다. "
                + "기존 워크벤치 실행·채점·비용과 분리, 전사 캐시 없음.")
public interface StagedPipelineApi {

    @Operation(summary = "기본값 조회",
            description = "프롬프트 6종 원문(전사 시스템·사용자, 개념, 생성 시스템·사용자, 필터), 프롬프트별 자리표시자 목록, 옵션·모델 기본값. "
                    + "콘솔이 textarea·입력란 초기값으로 쓴다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "기본값", useReturnTypeSchema = true)
    })
    StagedDefaultsResponse defaults(Jwt jwt);

    @Operation(summary = "단계 파이프라인 실행 시작",
            description = "pdf·ppt·pptx 파일을 요청 창 크기·겹침으로 전사(항상 재전사, 캐시 없음)한 뒤 문장 청킹 → 청크별 개념·생성·필터를 병렬로 돌린다. "
                    + "즉시 runId 를 돌려주고 결과는 조회 API 로 폴링한다. 완료·실패 시 서버 파일(app.workbench.output-dir/staged-<runId>.json)에도 남는다. "
                    + "options·models·prompts 의 빈 항목은 기본값(GET /defaults).")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "실행 시작", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "fileId 누락, md·txt·doc·docx 등 지원 외 형식, 옵션 범위 오류(창 0·겹침 2·겹침 ≥ 창 등)"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 파일"),
            @ApiResponse(responseCode = "404", description = "파일을 찾을 수 없음")
    })
    StagedRunStartedResponse start(Jwt jwt, StartStagedRunRequest request);

    @Operation(summary = "단계 파이프라인 실행 조회",
            description = "설정(옵션·모델·프롬프트), 전사 창 표·전사본, 청킹(문장 수·임계·거리·컷·청크), 청크별 결과(상태·개념·생성 문항·필터 판정·호출 기록), "
                    + "통과 문항 목록, 요약. RUNNING 동안은 끝난 청크까지만 채워진다. 서버 재기동 후에는 파일에서 되살린다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "실행 상태와 결과", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 실행"),
            @ApiResponse(responseCode = "404", description = "실행을 찾을 수 없음")
    })
    StagedRunResponse get(Jwt jwt, @Parameter(description = "실행 ID", required = true) String runId);
}
