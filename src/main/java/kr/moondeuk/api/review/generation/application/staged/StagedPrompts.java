package kr.moondeuk.api.review.generation.application.staged;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 단계 파이프라인 프롬프트 8종(단계 4개 × 시스템·사용자) — 콘솔 textarea 에서 편집돼 요청 본문에 실려 온다. 비거나 공백인 항목은
// 서버 기본값(withDefaults). 개념·필터 시스템 프롬프트 기본값은 JSON 전용 공용 문구지만 편집할 수 있다(응답 형식은 스키마가 강제).
// PLACEHOLDERS 는 키마다 치환되는 자리표시자 — UI 안내용이자 각 단계가 render 에 넘기는 키의 계약.
public record StagedPrompts(
        String transcribeSystem,
        String transcribeUser,
        String conceptSystem,
        String conceptUser,
        String generateSystem,
        String generateUser,
        String filterSystem,
        String filterUser
) {

    public static final Map<String, List<String>> PLACEHOLDERS = placeholders();

    private static Map<String, List<String>> placeholders() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        map.put("transcribeSystem", List.of());
        map.put("transcribeUser", List.of("n"));
        map.put("conceptSystem", List.of());
        map.put("conceptUser", List.of("document", "max"));
        map.put("generateSystem", List.of());
        map.put("generateUser", List.of("document", "concepts", "perConcept"));
        map.put("filterSystem", List.of());
        map.put("filterUser", List.of("document", "concepts", "quizzes"));
        return Collections.unmodifiableMap(map);
    }

    // null·공백 항목만 기본으로 바꾼다 — 사용자가 손댄 항목은 그대로
    public StagedPrompts withDefaults(StagedPrompts defaults) {
        return new StagedPrompts(
                orDefault(transcribeSystem, defaults.transcribeSystem()),
                orDefault(transcribeUser, defaults.transcribeUser()),
                orDefault(conceptSystem, defaults.conceptSystem()),
                orDefault(conceptUser, defaults.conceptUser()),
                orDefault(generateSystem, defaults.generateSystem()),
                orDefault(generateUser, defaults.generateUser()),
                orDefault(filterSystem, defaults.filterSystem()),
                orDefault(filterUser, defaults.filterUser()));
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
