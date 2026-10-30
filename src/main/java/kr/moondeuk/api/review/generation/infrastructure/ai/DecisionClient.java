package kr.moondeuk.api.review.generation.infrastructure.ai;

import java.util.List;

// 정해 둔 선택지 중 하나를 고르게 하는 판정 호출 — 글을 생성하지 않고 선택지별 확률을 돌려준다(OpenAI Decisions API).
// 지금은 워크벤치 회전 판정만 쓴다. 입력 파트는 순서대로 user 메시지에 실린다(라벨 텍스트 → 이미지 → 라벨 텍스트 → 이미지 …).
public interface DecisionClient {

    ChoiceDecision choose(String modelId, List<InputPart> input, String imageDetail, ChoiceQuestion question);

    // 입력 파트 — 텍스트 또는 이미지(base64 data URL 로 실린다)
    sealed interface InputPart permits TextPart, ImagePart {
    }

    record TextPart(String text) implements InputPart {
    }

    record ImagePart(String mimeType, byte[] bytes) implements InputPart {
    }

    record Choice(String value, String description) {
    }

    record ChoiceQuestion(String name, String instructions, List<Choice> choices) {

        public ChoiceQuestion {
            choices = List.copyOf(choices);
        }
    }

    record Probability(String value, double probability) {
    }

    // choice 는 거절(refusal)이면 null — 그때 probabilities 는 비고 refusal 에 사유가 남는다. inputTokens 는 응답 usage 실측값
    record ChoiceDecision(String choice, List<Probability> probabilities, Double confidence, String refusal,
                          long inputTokens, long durationMs) {

        public ChoiceDecision {
            probabilities = probabilities == null ? List.of() : List.copyOf(probabilities);
        }

        public double probabilityOf(String value) {
            return probabilities.stream()
                    .filter(p -> p.value().equals(value))
                    .mapToDouble(Probability::probability)
                    .findFirst()
                    .orElse(0.0);
        }
    }
}
