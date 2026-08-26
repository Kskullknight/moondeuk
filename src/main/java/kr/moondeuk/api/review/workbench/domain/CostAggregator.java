package kr.moondeuk.api.review.workbench.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

// 트레이스 호출 목록을 파이프라인별 비용으로 합산한다. 순수 함수.
public final class CostAggregator {

    private CostAggregator() {
    }

    // quizCounts: 파이프라인 id → 생성 문항 수 (문항당 비용 계산용, 0이면 null)
    public static Map<String, PipelineCost> aggregate(List<TracedLlmCall> calls, Map<String, Integer> quizCounts) {
        Map<String, Acc> accs = new LinkedHashMap<>();
        for (TracedLlmCall call : calls) {
            String pipeline = call.pipeline() == null ? "unknown" : call.pipeline();
            Acc acc = accs.computeIfAbsent(pipeline, k -> new Acc());
            acc.calls++;
            acc.prompt += call.promptTokens();
            acc.completion += call.completionTokens();
            if (call.totalCostUsd() == null) {
                acc.unpriced.add(call.model() == null ? "?" : call.model());
            } else {
                acc.cost += call.totalCostUsd();
            }
        }
        Map<String, PipelineCost> result = new LinkedHashMap<>();
        accs.forEach((pipeline, acc) -> {
            Integer quizzes = quizCounts.get(pipeline);
            Double perQuiz = quizzes == null || quizzes == 0 ? null : acc.cost / quizzes;
            result.put(pipeline, new PipelineCost(acc.calls, acc.prompt, acc.completion, acc.cost, perQuiz,
                    List.copyOf(acc.unpriced)));
        });
        return result;
    }

    private static final class Acc {
        int calls;
        long prompt;
        long completion;
        double cost;
        final TreeSet<String> unpriced = new TreeSet<>();
    }
}
