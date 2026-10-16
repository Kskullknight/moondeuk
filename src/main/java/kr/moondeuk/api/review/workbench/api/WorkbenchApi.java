package kr.moondeuk.api.review.workbench.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.workbench.api.dto.StartWorkbenchRunRequest;
import kr.moondeuk.api.review.workbench.api.dto.WorkbenchFilesResponse;
import kr.moondeuk.api.review.workbench.api.dto.WorkbenchRunResponse;
import kr.moondeuk.api.review.workbench.api.dto.WorkbenchRunStartedResponse;
import org.springframework.security.oauth2.jwt.Jwt;

// Swagger 문서 전용 인터페이스 — HTTP 매핑·바인딩은 구현체(WorkbenchController)가 담당한다
@Tag(name = "생성 워크벤치(실험)", description = "한 문서로 여러 청킹 파이프라인을 병렬 실행해 결과·지표를 비교한다 (DEV-442)")
public interface WorkbenchApi {

    @Operation(summary = "워크벤치 실행 시작",
            description = "마크다운·txt 파일을 1회 분할한 뒤 요청한 파이프라인(baseline·semantic·cluster 등)을 병렬 실행한다. "
                    + "pdf·ppt·pptx는 분할 대신 운영 텍스트 변환(페이지 창 → 텍스트)으로 청크를 만든다 — 텍스트 변환은 실행 시작 후 돌아 "
                    + "그동안 chunkCount가 0이고, 실패하면 실행이 FAILED가 된다. split은 텍스트 변환 청크에 적용되지 않는다. "
                    + "즉시 runId를 반환하고 결과는 조회 API로 폴링한다. 완료 시 서버 파일(app.workbench.output-dir)에도 남는다. "
                    + "split{minChars,maxChars,forceMergeChars}로 분할 파라미터를 덮어쓸 수 있다(모든 파이프라인 공통).")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "실행 시작", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "fileId·summaryModelId 누락, 알 수 없는 파이프라인, 지원하지 않는 형식(doc·docx)"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 파일"),
            @ApiResponse(responseCode = "404", description = "파일을 찾을 수 없음")
    })
    WorkbenchRunStartedResponse start(Jwt jwt, StartWorkbenchRunRequest request);

    @Operation(summary = "워크벤치 실행 조회",
            description = "파이프라인별 상태·문항(출처 청크 범위)·그룹·LLM 호출 기록·메타와 공통 지표(위치 십분위·중복률·토큰·지연)를 반환한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "실행 상태와 결과", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 실행"),
            @ApiResponse(responseCode = "404", description = "실행을 찾을 수 없음 (서버 재시작 후에는 파일만 남는다)")
    })
    WorkbenchRunResponse get(Jwt jwt, @Parameter(description = "실행 ID", required = true) String runId);

    @Operation(summary = "실행 비용 불러오기",
            description = "LangSmith에서 이 실행의 LLM 호출 실사용량과 비용(가격표 기준)을 불러와 파이프라인별로 합산해 저장한다. "
                    + "트레이스 내보내기 지연이 있어 완료 직후엔 비어 있을 수 있다 — 다시 호출하면 갱신된다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "비용이 채워진 실행", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "트레이싱 비활성 등 LangSmith 조회 불가"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 실행"),
            @ApiResponse(responseCode = "404", description = "실행을 찾을 수 없음")
    })
    WorkbenchRunResponse loadCosts(Jwt jwt, @Parameter(description = "실행 ID", required = true) String runId);

    @Operation(summary = "실행 채점 저장",
            description = "슬롯 키 → 문항 인덱스(0-base) → PASS|FAIL 을 통째로 저장한다(부분 갱신 아님). 결과 파일에도 남는다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "채점이 반영된 실행", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "없는 슬롯·문항 인덱스, PASS/FAIL 외 값"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 실행"),
            @ApiResponse(responseCode = "404", description = "실행을 찾을 수 없음")
    })
    WorkbenchRunResponse grade(Jwt jwt, @Parameter(description = "실행 ID", required = true) String runId,
                               java.util.Map<String, java.util.Map<String, String>> grades);

    @Operation(summary = "텍스트 변환 결과를 마크다운 파일로 저장",
            description = "pdf·ppt·pptx 의 페이지 텍스트 변환 결과(캐시)를 이어 붙여 본인의 md 파일로 저장한다. 다음 실행부터 그 md 를 고르면 변환 단계 없이 분할부터 돈다. "
                    + "transcribeModelId 는 실행 슬롯에서 쓴 변환 모델과 같아야 캐시를 맞춘다(생략 시 서버 기본, 캐시가 없으면 그 자리에서 변환). 같은 이름의 md 가 있으면 덮어쓴다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "저장된 md 파일", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "pdf·ppt·pptx 가 아닌 파일"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 파일"),
            @ApiResponse(responseCode = "404", description = "파일을 찾을 수 없음")
    })
    WorkbenchFilesResponse.FileItem saveTranscriptAsMarkdown(Jwt jwt,
                                                            @Parameter(description = "원본 pdf·ppt·pptx 파일 ID", required = true) String fileId,
                                                            @Parameter(description = "변환 모델 ID(실행 슬롯과 동일하게, 생략 시 서버 기본)") String transcribeModelId);

    @Operation(summary = "워크벤치 대상 파일 목록", description = "본인의 콘텐츠를 형식별로 최신순 반환한다 (UI 파일 선택용). fileType 생략 시 마크다운(MD).")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "파일 목록", useReturnTypeSchema = true)})
    WorkbenchFilesResponse files(Jwt jwt, @Parameter(description = "파일 형식(기본 MD)") FileType fileType);
}
