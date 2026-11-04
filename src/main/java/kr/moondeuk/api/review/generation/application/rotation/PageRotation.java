package kr.moondeuk.api.review.generation.application.rotation;

import java.util.List;

import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.Probability;

// 쪽 하나의 회전 판정 결과(DEV-629). angle 은 고른 칸의 시계 보정각(unreadable·거절·오류면 null), probability 는 고른 칸의 확률,
// applied 는 실제로 돌릴지(angle ≠ 0 이고 probability ≥ 문턱). error 는 호출 실패 사유 — 그 쪽은 원본 그대로(fail-open).
public record PageRotation(
        int page,
        String choice,
        Integer angle,
        double probability,
        Double confidence,
        List<Probability> probabilities,
        boolean applied,
        String refusal,
        String error,
        long inputTokens,
        long durationMs
) {

    public PageRotation {
        probabilities = probabilities == null ? List.of() : List.copyOf(probabilities);
    }

    public static PageRotation failed(int page, String error) {
        return new PageRotation(page, null, null, 0, null, List.of(), false, null, error, 0, 0);
    }

    public boolean upright() {
        return "upright".equals(outcome());
    }

    // 계측 태그 — rotated·upright·below_threshold·undecided·error
    public String outcome() {
        if (error != null) {
            return "error";
        }
        if (angle == null) {
            return "undecided";
        }
        if (applied) {
            return "rotated";
        }
        return angle == 0 ? "upright" : "below_threshold";
    }
}
