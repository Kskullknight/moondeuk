package kr.moondeuk.api.review.generation.infrastructure.ai;

import java.util.List;

// LLM에 전달할 퀴즈 소스: 본문 문서 + 본문에 등장하는 이미지들(등장 순서 오름차순).
// OTHER(첨부 불가) 이미지도 목록에 포함된다 — 첨부 여부는 어댑터가 판단하고,
// 미첨부분은 본문 표식([이미지 N · 미첨부])으로 알려 환각을 막는다.
public record QuizSourceDocument(String documentUrl, List<QuizSourceImage> images) {

    public static QuizSourceDocument withoutImages(String documentUrl) {
        return new QuizSourceDocument(documentUrl, List.of());
    }
}
