package kr.moondeuk.api.review.generation.infrastructure.ai;

import kr.moondeuk.api.content.domain.ImageType;

// 퀴즈 소스 문서에 딸린 이미지 한 장. DB(notion_image)에 형식·크기·순서가 이미 있으므로
// URL만 넘겨 어댑터가 다시 추론하게 하지 않고 그대로 전달한다.
// order는 본문 등장 순서(0부터) — 표식 [이미지 N]의 N은 order+1이다.
// downscaled: 이관 시 규격 초과로 축소·재인코딩된 파생본인지 — 관측(LangSmith) 전달용.
public record QuizSourceImage(String url, ImageType type, long size, int order, boolean downscaled) {
}
