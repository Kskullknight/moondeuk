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

    public record ClusterQuizzes(int index, List<Integer> members, List<QuizCommand> quizzes, LlmCallRecord call) {
    }

    public List<QuizCommand> allQuizzes() {
        return clusters.stream().flatMap(cluster -> cluster.quizzes().stream()).toList();
    }

    public List<Integer> emptyClusterIndexes() {
        return clusters.stream().filter(cluster -> cluster.quizzes().isEmpty()).map(ClusterQuizzes::index).toList();
    }

    public List<List<Integer>> clusterMembers() {
        return clusters.stream().map(ClusterQuizzes::members).toList();
    }
}
