package kr.moondeuk.api.review.generation.application;

// 파일 하나의 생성 방식 — V4: 문서 통째 1회 호출 / CLUSTER: 청킹→임베딩→클러스터별 생성 / PDF_SLICES: 페이지 슬라이스별 v4 /
// PDF_TRANSCRIBE: 페이지 창을 변환한 텍스트로 클러스터 경로 (DEV-422)
public enum GenerationRoute {
    V4, CLUSTER, PDF_SLICES, PDF_TRANSCRIBE
}
