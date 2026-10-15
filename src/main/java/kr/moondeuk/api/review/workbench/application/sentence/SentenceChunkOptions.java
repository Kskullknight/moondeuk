package kr.moondeuk.api.review.workbench.application.sentence;

import kr.moondeuk.api.review.workbench.application.pipeline.PipelineContext;

// 문장 청킹 옵션 — 파이프라인 슬롯 옵션(from)과 미리보기 요청(of) 두 입구가 같은 기본값을 쓴다.
// percentile: 거리 분포의 임계 백분위(초과만 컷). maxChars/minChars: 청크 크기 보정. minFragmentChars: 이보다 짧은 문장은 이웃에 병합.
// window: 경계 거리 창(1=인접 쌍, 2+=앞뒤 창 평균, TextTiling). 값 검증은 검출기·분할기 생성자가 한다.
public record SentenceChunkOptions(double percentile, int maxChars, int minChars, int minFragmentChars, int window) {

    public static final double DEFAULT_PERCENTILE = 95;
    public static final int DEFAULT_MAX_CHARS = 4000;
    public static final int DEFAULT_MIN_CHARS = 300;
    // "끝." 같은 짧은 문장은 임베딩 노이즈라 이웃 문장에 붙인다
    public static final int DEFAULT_MIN_FRAGMENT_CHARS = 20;

    public SentenceChunkOptions {
        window = Math.max(1, window);
    }

    public static SentenceChunkOptions from(PipelineContext context) {
        return of(context.doubleOptionOrNull("percentile"), context.intOptionOrNull("maxChars"),
                context.intOptionOrNull("minChars"), context.intOptionOrNull("minFragmentChars"),
                context.intOptionOrNull("window"));
    }

    // null 은 기본값
    public static SentenceChunkOptions of(Double percentile, Integer maxChars, Integer minChars, Integer minFragmentChars,
                                          Integer window) {
        return new SentenceChunkOptions(
                percentile == null ? DEFAULT_PERCENTILE : percentile,
                maxChars == null ? DEFAULT_MAX_CHARS : maxChars,
                minChars == null ? DEFAULT_MIN_CHARS : minChars,
                minFragmentChars == null ? DEFAULT_MIN_FRAGMENT_CHARS : minFragmentChars,
                window == null ? 1 : window);
    }
}
