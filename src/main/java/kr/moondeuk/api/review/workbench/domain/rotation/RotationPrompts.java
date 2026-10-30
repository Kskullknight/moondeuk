package kr.moondeuk.api.review.workbench.domain.rotation;

import kr.moondeuk.api.review.generation.application.rotation.PageRotationDetector;

// 방식별 입력 문구(이미지 앞 텍스트)와 질문 지시(questions[].instructions). 선택지 설명은 코드에 고정(RotationQuestions).
// 4방향 비교 기본 문구는 운영 판정기(PageRotationDetector)와 같은 값 — 워크벤치 결과가 운영과 같은 조건이 되도록.
// 빈 항목은 기본값으로 채운다 — 결과 파일만으로 실행 조건을 재현할 수 있게 채운 값을 저장한다.
public record RotationPrompts(String absolutePrompt, String absoluteInstructions, String comparePrompt,
                              String compareInstructions) {

    public static RotationPrompts defaults() {
        return new RotationPrompts(
                "The image is one page of a Korean student's study material (printed handouts, handwritten notes, "
                        + "scans or phone photos). It may have been rotated.",
                "How many degrees must this image be rotated clockwise so that its text reads upright "
                        + "(lines run left-to-right, top-to-bottom)? Judge from the characters and layout, "
                        + "not from whether the image is portrait or landscape.",
                PageRotationDetector.DEFAULT_PROMPT,
                PageRotationDetector.DEFAULT_INSTRUCTIONS);
    }

    public RotationPrompts withDefaults(RotationPrompts defaults) {
        return new RotationPrompts(
                pick(absolutePrompt, defaults.absolutePrompt()),
                pick(absoluteInstructions, defaults.absoluteInstructions()),
                pick(comparePrompt, defaults.comparePrompt()),
                pick(compareInstructions, defaults.compareInstructions()));
    }

    private static String pick(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
