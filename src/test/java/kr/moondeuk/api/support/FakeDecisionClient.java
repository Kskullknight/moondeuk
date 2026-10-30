package kr.moondeuk.api.support;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient;

// 판정 호출 페이크 — 실 Decisions API 호출 금지. 호출을 기록하고, decisions 큐가 비면 첫 선택지를 확률 0.8 로 고른다.
// failNext 가 양수면 그만큼 다음 호출을 실패시킨다(시험 단위 오류 격리 검증).
public class FakeDecisionClient implements DecisionClient {

    public record Call(String modelId, List<InputPart> input, String imageDetail, ChoiceQuestion question) {
    }

    public final List<Call> calls = new ArrayList<>();
    public final Deque<ChoiceDecision> decisions = new ConcurrentLinkedDeque<>();
    public int failNext;

    public void reset() {
        calls.clear();
        decisions.clear();
        failNext = 0;
    }

    @Override
    public synchronized ChoiceDecision choose(String modelId, List<InputPart> input, String imageDetail,
                                              ChoiceQuestion question) {
        calls.add(new Call(modelId, input, imageDetail, question));
        if (failNext > 0) {
            failNext--;
            throw new IllegalStateException("페이크 판정 실패");
        }
        ChoiceDecision queued = decisions.pollFirst();
        if (queued != null) {
            return queued;
        }
        List<Probability> probabilities = new ArrayList<>();
        for (int i = 0; i < question.choices().size(); i++) {
            probabilities.add(new Probability(question.choices().get(i).value(), i == 0 ? 0.8 : 0.05));
        }
        return new ChoiceDecision(question.choices().get(0).value(), probabilities, 0.6, null, 100, 5);
    }
}
