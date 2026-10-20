package kr.moondeuk.api.review.workbench.application.pipeline;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import kr.moondeuk.api.review.generation.application.sentence.SentenceChunkOptions;

// 파이프라인 실행 입력 — chunkEmbeddings는 지연·메모이즈된 공유 임베딩(임베딩을 안 쓰는 baseline은 비용을 안 낸다).
// summaryModelId·generationModelId는 실행 단위 기본 모델(WorkbenchRunService 가 비면 운영 생성 모델로 채운다 — null 이 아니다, DEV-596). options는 이 슬롯의 오버라이드 —
// 호출 역할별 모델은 options[summaryModelId|generationModelId|importanceModelId|conceptModelId|verifyModelId]가 실행 단위 값을 덮어쓴다(아래 *Model()).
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

    // 문장 청킹 슬롯 옵션(percentile·maxChars·minChars·minFragmentChars·window) — 비면 SentenceChunkOptions 기본값
    public SentenceChunkOptions sentenceChunkOptions() {
        return SentenceChunkOptions.of(doubleOptionOrNull("percentile"), intOptionOrNull("maxChars"),
                intOptionOrNull("minChars"), intOptionOrNull("minFragmentChars"), intOptionOrNull("window"));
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

    // 호출 역할별 모델 — 슬롯 옵션이 비어 있으면 실행 단위 모델, importance(세그먼트 중요도 평가)·concept(개념 추출)은 결정된 생성 모델로 후퇴
    public String summaryModel() {
        return stringOption("summaryModelId", summaryModelId);
    }

    public String generationModel() {
        return stringOption("generationModelId", generationModelId);
    }

    public String importanceModel() {
        return stringOption("importanceModelId", generationModel());
    }

    public String conceptModel() {
        return stringOption("conceptModelId", generationModel());
    }

    // 과생성 문항의 규칙 판정 모델 — 슬롯 옵션이 비면 그 슬롯의 생성 모델
    public String verifyModel() {
        return stringOption("verifyModelId", generationModel());
    }

    public String stringOption(String key, String defaultValue) {
        Object value = options.get(key);
        if (value instanceof String text && !text.isBlank()) {
            return text.trim();
        }
        return defaultValue;
    }
}
