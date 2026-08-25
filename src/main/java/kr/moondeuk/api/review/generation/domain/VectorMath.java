package kr.moondeuk.api.review.generation.domain;

// 임베딩 벡터 연산 — 경계 판정·문항 중복 계측이 공유한다. 순수 함수.
public final class VectorMath {

    private VectorMath() {
    }

    // 한쪽이라도 영벡터면 0 — 정의되지 않은 유사도를 "무관"으로 취급
    public static double cosine(float[] a, float[] b) {
        double dot = 0;
        double normA = 0;
        double normB = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0 || normB == 0) {
            return 0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
