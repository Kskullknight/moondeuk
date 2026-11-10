package kr.moondeuk.api.review.generation.domain.sentence;

import java.util.List;

import kr.moondeuk.api.review.generation.domain.VectorMath;

// 경계 거리 신호(시멘틱 개념 갈래) — 단위 i 와 i+1 사이 경계마다 거리 하나. window=1 은 인접 쌍의 코사인 거리(기존 semantic 과
// 같음), window=w≥2 는 TextTiling 식으로 앞 w개 단위 임베딩 평균과 뒤 w개 단위 임베딩 평균의 코사인 거리 — 짧은 조각 하나가
// 만드는 노이즈를 줄인다. 문서 끝단은 있는 만큼만 평균한다. 결정적이고 LLM 호출이 없다.
public final class WindowDistances {

    private WindowDistances() {
    }

    public static double[] compute(List<float[]> embeddings, int window) {
        if (window < 1) {
            throw new IllegalArgumentException("window 는 1 이상: " + window);
        }
        int n = embeddings.size();
        double[] distances = new double[Math.max(0, n - 1)];
        for (int i = 0; i < n - 1; i++) {
            distances[i] = distanceAt(embeddings, i, window);
        }
        return distances;
    }

    // 경계 i|i+1 하나의 거리 — 오른쪽 평균은 목록 끝에서 자른다(문서 끝단과 같은 규칙). 증분 청킹(DEV-694)이 받은 만큼만으로
    // 경계를 하나씩 계산할 때 쓴다: 오른쪽 창이 다 찼으면(i + window < size) 전체 계산과 같은 값이다
    public static double distanceAt(List<float[]> embeddings, int i, int window) {
        if (window < 1) {
            throw new IllegalArgumentException("window 는 1 이상: " + window);
        }
        int n = embeddings.size();
        float[] left = window == 1 ? embeddings.get(i) : mean(embeddings, Math.max(0, i - window + 1), i + 1);
        float[] right = window == 1 ? embeddings.get(i + 1) : mean(embeddings, i + 1, Math.min(n, i + 1 + window));
        return 1 - VectorMath.cosine(left, right);
    }

    // [from, to) 구간 벡터의 성분별 평균
    static float[] mean(List<float[]> embeddings, int from, int to) {
        int dim = embeddings.get(from).length;
        float[] sum = new float[dim];
        for (int i = from; i < to; i++) {
            float[] vector = embeddings.get(i);
            for (int d = 0; d < dim; d++) {
                sum[d] += vector[d];
            }
        }
        int count = to - from;
        for (int d = 0; d < dim; d++) {
            sum[d] /= count;
        }
        return sum;
    }
}
