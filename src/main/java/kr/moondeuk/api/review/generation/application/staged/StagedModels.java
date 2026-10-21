package kr.moondeuk.api.review.generation.application.staged;

// 단계별 LLM 모델 — 전사·개념·생성·필터·분류(route, DEV-630). null·공백은 서버 기본(실행 서비스는 네 단계 모두 app.workbench.staged.default-model-id).
// route 가 비면 개념 모델을 쓴다(분류는 개념 추출과 같은 입력을 읽는 짧은 호출). 실행 레코드에는 resolve 된 값이 남아 결과 파일만 봐도
// 어떤 모델이 쓰였는지 알 수 있다.
public record StagedModels(String transcribe, String concept, String generate, String filter, String route) {

    public StagedModels(String transcribe, String concept, String generate, String filter) {
        this(transcribe, concept, generate, filter, null);
    }

    public StagedModels resolve(String defaultTranscribe, String defaultGeneration) {
        String resolvedConcept = orDefault(concept, defaultGeneration);
        return new StagedModels(
                orDefault(transcribe, defaultTranscribe),
                resolvedConcept,
                orDefault(generate, defaultGeneration),
                orDefault(filter, defaultGeneration),
                orDefault(route, resolvedConcept));
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.strip();
    }
}
