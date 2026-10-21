package kr.moondeuk.api.review.workbench.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.generation.application.staged.StagedModels;
import kr.moondeuk.api.review.generation.application.staged.StagedOptions;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.workbench.application.staged.StagedRunService.StartStagedRun;

// 단계 파이프라인 시작 요청 — options·models·prompts 는 섹션째 생략 가능하고, 섹션 안의 빈 항목도 서버 기본값.
// 옵션 범위 검증은 toCommand(StagedOptions.of)에서 IllegalArgumentException → 400 (실행 생성 전, 요청 스레드).
public record StartStagedRunRequest(
        @Schema(description = "콘텐츠(파일) ID — pdf·ppt·pptx 만", requiredMode = Schema.RequiredMode.REQUIRED)
        String fileId,
        @Schema(description = "실행 메모(선택)")
        String label,
        Options options,
        Models models,
        Prompts prompts,
        @Schema(description = "트랙 라우터(DEV-630) — 청크마다 지식 유형을 분류해 트랙별 프롬프트로 돌린다(기본 false)")
        Boolean router
) {

    @Schema(description = "전사 창·문장 청킹·개념·문항 옵션 — null 은 기본값")
    public record Options(
            @Schema(description = "전사 창 페이지 수(기본 5, ≥1)") Integer pagesPerWindow,
            @Schema(description = "창 겹침 페이지(기본 1, 0|1, 창보다 작아야 함)") Integer overlapPages,
            @Schema(description = "청킹 거리 백분위 임계(기본 95)") Double percentile,
            @Schema(description = "청크 최대 글자(기본 4000)") Integer maxChars,
            @Schema(description = "청크 최소 글자(기본 300)") Integer minChars,
            @Schema(description = "이보다 짧은 문장은 이웃에 병합(기본 20)") Integer minFragmentChars,
            @Schema(description = "경계 거리 창(기본 1)") Integer window,
            @Schema(description = "청크당 개념 상한(비우면 없음 — 운영 기본, ≥1)") Integer maxConceptsPerChunk,
            @Schema(description = "개념당 생성 문항 수(기본 3, ≥1)") Integer quizzesPerConcept,
            @Schema(description = "개념당 유지 문항 수(비우면 필터 통과분 전부, 지정하면 점수순 상위 M개, ≥1)") Integer keepPerConcept
    ) {
        StagedOptions toOptions() {
            return StagedOptions.of(pagesPerWindow, overlapPages, percentile, maxChars, minChars, minFragmentChars,
                    window, maxConceptsPerChunk, quizzesPerConcept, keepPerConcept);
        }
    }

    @Schema(description = "단계별 모델 ID — null·공백은 서버 기본(전사: 운영 전사 모델, 나머지: 클러스터 생성 모델)")
    public record Models(String transcribe, String concept, String generate, String filter,
                         @Schema(description = "분류(route) 모델 — 비우면 개념 모델") String route) {
        StagedModels toModels() {
            return new StagedModels(transcribe, concept, generate, filter, route);
        }
    }

    @Schema(description = "프롬프트 8종(단계 4개 × 시스템·사용자) — null·공백은 서버 기본(GET /api/dev/staged/defaults). {name} 자리표시자만 치환")
    public record Prompts(String transcribeSystem, String transcribeUser, String conceptSystem, String conceptUser,
                          String generateSystem, String generateUser, String filterSystem, String filterUser) {
        StagedPrompts toPrompts() {
            return new StagedPrompts(transcribeSystem, transcribeUser, conceptSystem, conceptUser, generateSystem,
                    generateUser, filterSystem, filterUser);
        }
    }

    // null 섹션은 기본값(서비스가 채운다)
    public StartStagedRun toCommand() {
        return new StartStagedRun(fileId, label,
                options == null ? null : options.toOptions(),
                models == null ? null : models.toModels(),
                prompts == null ? null : prompts.toPrompts(), router);
    }
}
