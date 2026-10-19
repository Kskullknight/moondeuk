package kr.moondeuk.api.review.workbench.domain.rotation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.Trial;

// 방식 하나의 집계. answered = 선택지를 받은 시험(거절·오류 제외), accuracy = correct / answered.
// 문턱 표: 고른 선택지의 확률(byProbability) 또는 confidence(byConfidence)가 문턱 이상이고 unreadable 이 아닌 시험만
// "자동 회전"한다고 보고 coverage = 그 수 / answered, accuracy = 그중 정답 비율. 운영에서 문턱을 정할 근거다.
// confusion: 정답(행) → 모델 선택(열) 횟수, 행·열 모두 선택지 순서.
public record RotationSummary(
        RotationMethod method,
        int total,
        int answered,
        int correct,
        Double accuracy,
        int unreadable,
        int refused,
        int errors,
        Double avgInputTokens,
        Double avgDurationMs,
        List<ThresholdRow> byProbability,
        List<ThresholdRow> byConfidence,
        Map<String, Map<String, Integer>> confusion
) {

    public static final List<Double> THRESHOLDS = List.of(0.0, 0.5, 0.7, 0.9);

    public record ThresholdRow(double threshold, int covered, Double coverage, int correct, Double accuracy) {
    }

    @FunctionalInterface
    private interface Metric {
        double of(Trial trial);
    }

    public static RotationSummary of(RotationMethod method, List<Trial> trials) {
        List<Trial> answered = trials.stream().filter(Trial::answered).toList();
        int correct = (int) answered.stream().filter(Trial::correct).count();
        int unreadable = (int) answered.stream().filter(t -> RotationMethod.UNREADABLE.equals(t.choice())).count();
        int refused = (int) trials.stream().filter(t -> !t.answered() && t.refusal() != null).count();
        int errors = (int) trials.stream().filter(t -> t.error() != null).count();
        List<Trial> called = trials.stream().filter(t -> t.error() == null).toList();
        Double avgTokens = called.isEmpty() ? null
                : called.stream().mapToLong(Trial::inputTokens).average().orElse(0);
        Double avgMs = called.isEmpty() ? null : called.stream().mapToLong(Trial::durationMs).average().orElse(0);
        return new RotationSummary(method, trials.size(), answered.size(), correct, ratio(correct, answered.size()),
                unreadable, refused, errors, avgTokens, avgMs,
                thresholds(answered, Trial::chosenProbability),
                thresholds(answered, t -> t.confidence() == null ? 0.0 : t.confidence()),
                confusion(method, answered));
    }

    private static List<ThresholdRow> thresholds(List<Trial> answered, Metric metric) {
        return THRESHOLDS.stream().map(threshold -> {
            List<Trial> covered = answered.stream()
                    .filter(t -> !RotationMethod.UNREADABLE.equals(t.choice()))
                    .filter(t -> metric.of(t) >= threshold)
                    .toList();
            int correct = (int) covered.stream().filter(Trial::correct).count();
            return new ThresholdRow(threshold, covered.size(), ratio(covered.size(), answered.size()), correct,
                    ratio(correct, covered.size()));
        }).toList();
    }

    private static Map<String, Map<String, Integer>> confusion(RotationMethod method, List<Trial> answered) {
        List<String> values = method.choiceValues();
        Map<String, Map<String, Integer>> table = new LinkedHashMap<>();
        for (String expected : values.subList(0, values.size() - 1)) {
            Map<String, Integer> row = new LinkedHashMap<>();
            values.forEach(v -> row.put(v, 0));
            table.put(expected, row);
        }
        for (Trial trial : answered) {
            Map<String, Integer> row = table.get(trial.expected());
            if (row != null && row.containsKey(trial.choice())) {
                row.merge(trial.choice(), 1, Integer::sum);
            }
        }
        return table;
    }

    private static Double ratio(int numerator, int denominator) {
        return denominator == 0 ? null : (double) numerator / denominator;
    }
}
