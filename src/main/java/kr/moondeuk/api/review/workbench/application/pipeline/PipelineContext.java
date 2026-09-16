package kr.moondeuk.api.review.workbench.application.pipeline;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

// 파이프라인 실행 입력 — chunkEmbeddings는 지연·메모이즈된 공유 임베딩(임베딩을 안 쓰는 v4·refine은 비용을 안 낸다).
// generationModelId는 배분·생성 모델(null이면 서버 기본 프로덕션 모델). options는 요청에서 이 파이프라인 몫만 좁혀진 오버라이드.
public record PipelineContext(
        Supplier<List<float[]>> chunkEmbeddings,
        String summaryModelId,
        String generationModelId,
        int totalBudget,
        Map<String, Object> options
) {

    public int intOption(String key, int defaultValue) {
        Integer value = intOptionOrNull(key);
        return value == null ? defaultValue : value;
    }

    // 없거나 비어 있으면 null — 호출 측이 "지정 안 함"을 구분해야 할 때(서비스 기본값 위임)
    public Integer intOptionOrNull(String key) {
        Object value = options.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            return Integer.parseInt(text.trim());
        }
        return null;
    }

    public Double doubleOptionOrNull(String key) {
        Object value = options.get(key);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            return Double.parseDouble(text.trim());
        }
        return null;
    }

    // "true"/"false" 문자열도 허용 — 폼 입력이 문자열로 올 수 있다
    public boolean boolOption(String key, boolean defaultValue) {
        Object value = options.get(key);
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value instanceof String text && !text.isBlank()) {
            return Boolean.parseBoolean(text.trim());
        }
        return defaultValue;
    }

    public String stringOption(String key, String defaultValue) {
        Object value = options.get(key);
        if (value instanceof String text && !text.isBlank()) {
            return text.trim();
        }
        return defaultValue;
    }
}
