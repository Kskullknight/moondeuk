package kr.moondeuk.api.review.generation.domain;

// 잡 종류(DEV-634) — GENERATE 는 파일 → 새 폴더, REGENERATE 는 기존 폴더의 약점 기반 후속 퀴즈 교체(파일·크레딧 없음).
public enum QuizGenerationMode {
    GENERATE,
    REGENERATE
}
