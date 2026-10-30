package kr.moondeuk.api.review.workbench.api.dto;

// 문장 청킹 미리보기 요청 — null 은 서버 기본값(SentenceChunkOptions). transcribeModelId 는 pdf·ppt·pptx 에서만 의미.
public record SentenceSplitPreviewRequest(String fileId, Double percentile, Integer maxChars, Integer minChars,
                                          Integer minFragmentChars, Integer window, String transcribeModelId) {
}
