package kr.moondeuk.api.review.generation.application;

// 파일 하나의 생성 방식(어떻게 나눠 LLM 에 보내는가) — DEV-422
//  WHOLE_FILE: 파일 통째 1회 호출(기존 방식. 프롬프트 버전 v4 를 쓰지만 경로 이름은 분할 방식으로 부른다)
//  CLUSTER: 청킹→임베딩→클러스터별 생성
//  PDF_SLICES: 페이지 슬라이스별 통째 호출
//  PDF_TRANSCRIBE: 페이지 창을 텍스트로 변환한 뒤 클러스터 경로
public enum GenerationRoute {
    WHOLE_FILE, CLUSTER, PDF_SLICES, PDF_TRANSCRIBE
}
