package kr.moondeuk.api.review.workbench.application.pipeline;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

// 파이프라인 실행 입력 — chunkEmbeddings는 지연·메모이즈된 공유 임베딩(임베딩을 안 쓰는 v4·refine은 비용을 안 낸다).
// options는 요청에서 이 파이프라인 몫만 좁혀진 오버라이드 (예: semantic의 targetChars).
public record PipelineContext(
        Supplier<List<float[]>> chunkEmbeddings,
        String summaryModelId,
        int totalBudget,
        Map<String, Object> options
) {

    public int intOption(String key, int defaultValue) {
        Object value = options.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            return Integer.parseInt(text.trim());
        }
        return defaultValue;
    }
}
