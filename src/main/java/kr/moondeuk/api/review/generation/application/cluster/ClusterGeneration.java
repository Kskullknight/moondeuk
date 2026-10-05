package kr.moondeuk.api.review.generation.application.cluster;

import java.util.List;
import java.util.Map;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

// 클러스터 생성 결과 — 운영은 allQuizzes()만, 워크벤치는 관측값 전부를 PipelineResult 로 옮긴다.
// clusters 는 문서 순서(최소 청크 인덱스 오름차순). 빈 클러스터도 항목으로 남긴다(quizzes 빈 목록).
public record ClusterGeneration(List<ClusterQuizzes> clusters, String learningGoal, String learningGoalSource,
                                List<String> concepts, String kMethod, int k, String kSource, int dendrogramK,
                                double[] mergeDistances, Map<String, Object> methodMeta,
                                List<LlmCallRecord> contextCalls, int quizzesPerCluster,
                                boolean injectLearningGoal) {

    // planned: 이 클러스터에 배분된 문항 수 — 목표 문항 수를 클러스터 원문 길이에 비례해 나눈 몫
    // emptyReason: 빈 클러스터의 원인 — 전부 거절이면 파일을 NOT_QUIZZABLE_SOURCE 로 분류하려고 남긴다 (DEV-598)
    public record ClusterQuizzes(int index, List<Integer> members, List<QuizCommand> quizzes, LlmCallRecord call,
                                 int planned, EmptyReason emptyReason) {

        // NONE: 문항 있음 / REFUSED: 생성 모델이 출제 거절 / INVALID: 구조 불량·빈 입력
        public enum EmptyReason { NONE, REFUSED, INVALID }
    }

    public List<QuizCommand> allQuizzes() {
        return clusters.stream().flatMap(cluster -> cluster.quizzes().stream()).toList();
    }

    public List<Integer> emptyClusterIndexes() {
        return clusters.stream().filter(cluster -> cluster.quizzes().isEmpty()).map(ClusterQuizzes::index).toList();
    }

    // 클러스터가 하나 이상이고 전부 거절로 비었을 때만 참 — 구조 불량이 섞이면 재시도 여지가 있어 AI_ERROR 로 둔다
    public boolean allRefused() {
        return !clusters.isEmpty() && clusters.stream()
                .allMatch(cluster -> cluster.emptyReason() == ClusterQuizzes.EmptyReason.REFUSED);
    }

    public List<List<Integer>> clusterMembers() {
        return clusters.stream().map(ClusterQuizzes::members).toList();
    }
}
