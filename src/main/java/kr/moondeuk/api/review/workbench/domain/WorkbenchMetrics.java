package kr.moondeuk.api.review.workbench.domain;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.VectorMath;

import java.util.List;

// 공통 지표 계산 — 순수 함수. 임베딩은 호출 측(WorkbenchMetricsService)이 구해서 넘긴다.
public final class WorkbenchMetrics {

    private static final int DECILES = 10;

    private WorkbenchMetrics() {
    }

    // 문항이 나온 청크 범위의 중간 인덱스를 문서 길이로 정규화해 십분위에 넣는다.
    // 출처를 모르는 문항이 하나라도 있으면(v4) 분포를 말할 수 없으므로 null.
    public static int[] positionDeciles(List<Provenance> provenances, int chunkCount) {
        if (chunkCount <= 0 || provenances.stream().anyMatch(p -> p == null)) {
            return null;
        }
        int[] deciles = new int[DECILES];
        for (Provenance provenance : provenances) {
            int decile = (int) Math.floor(provenance.midpoint() / chunkCount * DECILES);
            deciles[Math.min(DECILES - 1, Math.max(0, decile))]++;
        }
        return deciles;
    }

    // 쌍별 코사인 ≥ 임계인 문항 쌍 수 — O(n²)이지만 n은 예산(수십) 수준
    public static int duplicatePairs(List<float[]> questionEmbeddings, double threshold) {
        int pairs = 0;
        for (int i = 0; i < questionEmbeddings.size(); i++) {
            for (int j = i + 1; j < questionEmbeddings.size(); j++) {
                if (VectorMath.cosine(questionEmbeddings.get(i), questionEmbeddings.get(j)) >= threshold) {
                    pairs++;
                }
            }
        }
        return pairs;
    }

    public static double duplicateRate(int duplicatePairs, int quizCount) {
        if (quizCount < 2) {
            return 0;
        }
        return duplicatePairs / (quizCount * (quizCount - 1) / 2.0);
    }

    public static int estimatedTokens(List<LlmCallRecord> calls) {
        return calls.stream().mapToInt(call -> call.inputTokens() + call.outputTokens()).sum();
    }
}
