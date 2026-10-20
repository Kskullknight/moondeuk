package kr.moondeuk.api.review.generation.application.staged;

import kr.moondeuk.api.review.generation.application.sentence.SentenceChunkOptions;

// 단계 파이프라인 실행 옵션 — 전사 창(크기·겹침), 문장 청킹(SentenceChunkOptions), 청크당 개념 상한, 개념당 생성 문항 수,
// 개념당 유지 문항 수(keepPerConcept — 점수순 상위 M개만, 레코드에 null 이면 필터 통과분 전부 유지. 요청 입구 of 는 null 을 기본값 1 로 채운다).
// null 은 기본값, 범위 위반은 IllegalArgumentException(400). 겹침은 0|1 만 — 전사 프롬프트가 겹친 첫 장 1장만 문맥 제외를
// 지시하므로 2 이상이면 중복 전사가 생긴다(PdfTranscriptionService 와 같은 이유). 겹침 ≥ 창 조합은 PdfSliceParams.fixedPages 가
// 거부하지만 실행을 만들기 전 여기서 먼저 400 으로 거른다.
public record StagedOptions(
        int pagesPerWindow,
        int overlapPages,
        SentenceChunkOptions chunk,
        int maxConceptsPerChunk,
        int quizzesPerConcept,
        Integer keepPerConcept
) {

    // 기본값은 2026-10-16 실험 설정(run staged-050c58cd) — 창 5쪽·겹침 없음, 청킹 백분위 99·5,000자·500자, 청크당 개념 10,
    // 개념당 생성 3·유지 1. 문장 청킹 기본값은 문장 파이프라인(SentenceChunkOptions)과 따로 둔다
    public static final int DEFAULT_PAGES_PER_WINDOW = 5;
    public static final int DEFAULT_OVERLAP_PAGES = 0;
    public static final double DEFAULT_PERCENTILE = 99;
    public static final int DEFAULT_MAX_CHARS = 5000;
    public static final int DEFAULT_MIN_CHARS = 500;
    public static final int DEFAULT_MAX_CONCEPTS_PER_CHUNK = 10;
    public static final int DEFAULT_QUIZZES_PER_CONCEPT = 3;
    public static final int DEFAULT_KEEP_PER_CONCEPT = 1;

    public StagedOptions {
        if (pagesPerWindow < 1) {
            throw new IllegalArgumentException("pagesPerWindow 는 1 이상: " + pagesPerWindow);
        }
        if (overlapPages < 0 || overlapPages > 1 || overlapPages >= pagesPerWindow) {
            throw new IllegalArgumentException("overlapPages 는 0 또는 1 이고 pagesPerWindow 보다 작아야 함: overlapPages="
                    + overlapPages + ", pagesPerWindow=" + pagesPerWindow);
        }
        if (chunk == null) {
            chunk = SentenceChunkOptions.of(null, null, null, null, null);
        }
        if (maxConceptsPerChunk < 1) {
            throw new IllegalArgumentException("maxConceptsPerChunk 는 1 이상: " + maxConceptsPerChunk);
        }
        if (quizzesPerConcept < 1) {
            throw new IllegalArgumentException("quizzesPerConcept 는 1 이상: " + quizzesPerConcept);
        }
        if (keepPerConcept != null && keepPerConcept < 1) {
            throw new IllegalArgumentException("keepPerConcept 는 비우거나 1 이상: " + keepPerConcept);
        }
    }

    public static StagedOptions defaults() {
        return of(null, null, null, null, null, null, null, null, null, null);
    }

    // null 은 기본값 — 요청 DTO 의 Integer/Double 을 그대로 받는다. keepPerConcept 도 null 이면 기본값(1) — 필터 통과분을 전부
    // 남기려면 큰 값을 준다
    public static StagedOptions of(Integer pagesPerWindow, Integer overlapPages, Double percentile, Integer maxChars,
                                   Integer minChars, Integer minFragmentChars, Integer window,
                                   Integer maxConceptsPerChunk, Integer quizzesPerConcept, Integer keepPerConcept) {
        return new StagedOptions(
                pagesPerWindow == null ? DEFAULT_PAGES_PER_WINDOW : pagesPerWindow,
                overlapPages == null ? DEFAULT_OVERLAP_PAGES : overlapPages,
                SentenceChunkOptions.of(percentile == null ? DEFAULT_PERCENTILE : percentile,
                        maxChars == null ? DEFAULT_MAX_CHARS : maxChars,
                        minChars == null ? DEFAULT_MIN_CHARS : minChars, minFragmentChars, window),
                maxConceptsPerChunk == null ? DEFAULT_MAX_CONCEPTS_PER_CHUNK : maxConceptsPerChunk,
                quizzesPerConcept == null ? DEFAULT_QUIZZES_PER_CONCEPT : quizzesPerConcept,
                keepPerConcept == null ? DEFAULT_KEEP_PER_CONCEPT : keepPerConcept);
    }
}
