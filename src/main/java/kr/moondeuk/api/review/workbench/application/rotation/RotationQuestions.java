package kr.moondeuk.api.review.workbench.application.rotation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.Choice;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ChoiceQuestion;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ImagePart;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.InputPart;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.TextPart;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationMethod;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationPrompts;

// 방식별 Decisions 요청 조립 — 질문 이름·선택지 설명은 고정, 입력 문구·지시는 RotationPrompts(화면에서 편집).
// 선택지 값은 RotationMethod.choiceValues() 와 같은 순서다(혼동표 열 순서).
final class RotationQuestions {

    static final String QUESTION_NAME = "rotation";

    private static final List<Choice> ABSOLUTE_CHOICES = List.of(
            new Choice("0", "Already upright; no rotation needed"),
            new Choice("90", "Text currently runs bottom-to-top (page turned 90° counter-clockwise); "
                    + "rotate 90° clockwise to fix"),
            new Choice("180", "Upside down; rotate 180° to fix"),
            new Choice("270", "Text currently runs top-to-bottom (page turned 90° clockwise); "
                    + "rotate 270° clockwise (90° counter-clockwise) to fix"),
            new Choice(RotationMethod.UNREADABLE, "No readable text, or the orientation cannot be determined"));

    private static final List<Choice> COMPARE_CHOICES = List.of(
            new Choice("A", "Image A is upright"),
            new Choice("B", "Image B is upright"),
            new Choice("C", "Image C is upright"),
            new Choice("D", "Image D is upright"),
            new Choice(RotationMethod.UNREADABLE, "No readable text, or none can be judged upright"));

    private RotationQuestions() {
    }

    static ChoiceQuestion question(RotationMethod method, RotationPrompts prompts) {
        return method == RotationMethod.ABSOLUTE
                ? new ChoiceQuestion(QUESTION_NAME, prompts.absoluteInstructions(), ABSOLUTE_CHOICES)
                : new ChoiceQuestion(QUESTION_NAME, prompts.compareInstructions(), COMPARE_CHOICES);
    }

    // ABSOLUTE: [문구, 이미지]. COMPARE: [문구, "Image A:", 이미지, "Image B:", 이미지, …]
    static List<InputPart> input(RotationMethod method, RotationPrompts prompts, Map<Integer, byte[]> rotations,
                                 Integer appliedRotation, List<Integer> cellRotations, String mimeType) {
        List<InputPart> parts = new ArrayList<>();
        if (method == RotationMethod.ABSOLUTE) {
            parts.add(new TextPart(prompts.absolutePrompt()));
            parts.add(new ImagePart(mimeType, rotations.get(appliedRotation)));
            return parts;
        }
        parts.add(new TextPart(prompts.comparePrompt()));
        for (int cell = 0; cell < cellRotations.size(); cell++) {
            parts.add(new TextPart("Image " + RotationMethod.LABELS.get(cell) + ":"));
            parts.add(new ImagePart(mimeType, rotations.get(cellRotations.get(cell))));
        }
        return parts;
    }
}
