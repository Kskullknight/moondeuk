package kr.moondeuk.api.review.workbench.application.staged;

// 단계별 LLM 모델 — 전사·개념·생성·필터. null·공백은 서버 기본(전사는 운영 전사 모델, 나머지 셋은 클러스터 생성 모델).
// 실행 레코드에는 resolve 된 값이 남아 결과 파일만 봐도 어떤 모델이 쓰였는지 알 수 있다.
public record StagedModels(String transcribe, String concept, String generate, String filter) {

    public StagedModels resolve(String defaultTranscribe, String defaultGeneration) {
        return new StagedModels(
                orDefault(transcribe, defaultTranscribe),
                orDefault(concept, defaultGeneration),
                orDefault(generate, defaultGeneration),
                orDefault(filter, defaultGeneration));
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.strip();
    }
}
