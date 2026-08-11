package kr.moondeuk.api.review.generation.infrastructure.ai;

// DEV-415 적층 실험 — 세그먼트 경계 판정용 텍스트 임베딩 포트.
public interface EmbeddingClient {

    float[] embed(String text);
}
