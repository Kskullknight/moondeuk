package kr.moondeuk.api.review.generation.infrastructure.ai.transcribe;

import java.util.List;

// PDF 텍스트 변환(DEV-422) 결과 캐시 페이로드 — 페이지 창(슬라이스)마다 변환한 텍스트를 프로필별로 재사용한다.
// 프로필(페이지 창 크기·겹침·모델·파일 크기)이 같으면 재생성 때 그대로 재사용하고 다르면 새로 변환한다.
public record PdfTranscript(String modelId, int pagesPerChunk, int overlapPages, List<Page> pages) {

    // pageStart/pageEnd는 원본 PdfSliceArtifact와 동일하게 1-based 양끝 포함.
    public record Page(int pageStart, int pageEnd, String text) {
    }
}
