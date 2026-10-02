package kr.moondeuk.api.review.generation.application.cluster;

// 클러스터 생성 옵션 — 워크벤치는 슬롯 옵션에서, 운영은 프로퍼티에서 채운다 (DEV-422).
// kMethod: concepts(LLM 개념 수, DEV-417 채택) | dendrogram(병합 거리 급증점) | leiden(kNN+Leiden).
// generationModelId null = 프로덕션 기본 모델. conceptModelId 는 개념 추출(concepts) 전용 — null 이면 generationModelId 를 따른다.
// summaryModelId 는 dendrogram·leiden 의 학습 목표 요약에만 쓴다.
public record ClusterOptions(String kMethod, int quizzesPerCluster, boolean injectLearningGoal,
                             int leidenNeighbors, double leidenResolution, int totalBudget,
                             String generationModelId, String conceptModelId, String summaryModelId) {

    public ClusterOptions {
        if (conceptModelId == null) {
            conceptModelId = generationModelId;
        }
        if (!kMethod.equals("concepts") && !kMethod.equals("dendrogram") && !kMethod.equals("leiden")) {
            throw new IllegalArgumentException("kMethod는 concepts, dendrogram, leiden 중 하나: " + kMethod);
        }
        if (quizzesPerCluster < 1) {
            throw new IllegalArgumentException("quizzesPerCluster는 1 이상: " + quizzesPerCluster);
        }
        if (totalBudget < 1) {
            throw new IllegalArgumentException("totalBudget은 1 이상: " + totalBudget);
        }
    }

    // 운영 기본 — 클러스터당 최소 1문항(나머지는 분량 비례 배분), 학습 목표 주입, 프로덕션 생성 모델 (DEV-417 채택 레시피)
    public static ClusterOptions production(int totalBudget, String kMethod, String summaryModelId) {
        return new ClusterOptions(kMethod, 1, true, 10, 1.0, totalBudget, null, null, summaryModelId);
    }
}
