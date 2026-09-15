package kr.moondeuk.api.review.workbench.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 실행 슬롯 — 파이프라인 하나 + 그 옵션. 같은 파이프라인을 다른 옵션으로 한 실행에 여러 번 태울 수 있다 (2026-09-10).
// key는 결과(outcomes·metrics·costs)의 식별자: 파이프라인이 한 번만 쓰이면 그 id, 여러 번이면 "id#1", "id#2" …
public record RunSlot(String key, String pipeline, Map<String, Object> options) {

    public RunSlot {
        if (pipeline == null || pipeline.isBlank()) {
            throw new IllegalArgumentException("슬롯의 파이프라인은 필수입니다");
        }
        options = options == null ? Map.of() : Map.copyOf(options);
    }

    // 키 없는 슬롯(요청)에 키를 부여한다 — 순서 보존
    public static List<RunSlot> assignKeys(List<RunSlot> slots) {
        Map<String, Integer> total = new LinkedHashMap<>();
        for (RunSlot slot : slots) {
            total.merge(slot.pipeline(), 1, Integer::sum);
        }
        Map<String, Integer> seen = new LinkedHashMap<>();
        List<RunSlot> keyed = new ArrayList<>();
        for (RunSlot slot : slots) {
            int ordinal = seen.merge(slot.pipeline(), 1, Integer::sum);
            String key = total.get(slot.pipeline()) == 1 ? slot.pipeline() : slot.pipeline() + "#" + ordinal;
            keyed.add(new RunSlot(key, slot.pipeline(), slot.options()));
        }
        return keyed;
    }

    // 옛 형식(파이프라인 id 목록 + id별 옵션)을 슬롯으로 — 호환용
    public static List<RunSlot> fromPipelines(List<String> pipelineIds, Map<String, Map<String, Object>> options) {
        Map<String, Map<String, Object>> safe = options == null ? Map.of() : options;
        return pipelineIds.stream()
                .map(id -> new RunSlot(id, id, safe.getOrDefault(id, Map.of())))
                .toList();
    }
}
