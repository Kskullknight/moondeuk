package kr.moondeuk.api.review.workbench.application.staged;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;

// 단계 파이프라인 기본 프롬프트 — 콘솔이 GET /defaults 로 받아 textarea 초기값으로 쓰고, 요청에서 비운 항목을 채우는 원문.
// 전사·개념은 운영/실험 템플릿을 그대로, 생성 시스템은 운영 v4(QuizPromptProvider), 생성·필터 사용자 프롬프트는 이 파이프라인
// 전용 .st, 개념·필터 시스템은 JSON 전용 공용 문구(cluster-extract-system.st). 템플릿은 StringTemplate 으로 렌더링하지 않고 PromptText 로 {name} 만 치환하므로 본문에 다른 중괄호가 있어도 된다.
@Component
public class StagedPromptDefaults {

    private final StagedPrompts defaults;

    public StagedPromptDefaults(
            @Value("classpath:prompts/pdf-transcribe-system.st") Resource transcribeSystemResource,
            @Value("classpath:prompts/pdf-transcribe-user.st") Resource transcribeUserResource,
            @Value("classpath:prompts/concept-group-extract-user.st") Resource conceptUserResource,
            @Value("classpath:prompts/staged-generate-user.st") Resource generateUserResource,
            @Value("classpath:prompts/staged-filter-user.st") Resource filterUserResource,
            @Value("classpath:prompts/cluster-extract-system.st") Resource jsonSystemResource,
            QuizPromptProvider quizPromptProvider) {
        String jsonSystemPrompt = read(jsonSystemResource);
        this.defaults = new StagedPrompts(
                read(transcribeSystemResource),
                read(transcribeUserResource),
                jsonSystemPrompt,
                read(conceptUserResource),
                quizPromptProvider.systemPrompt(),
                read(generateUserResource),
                jsonSystemPrompt,
                read(filterUserResource));
    }

    public StagedPrompts defaults() {
        return defaults;
    }

    // 프롬프트 키 → 치환되는 자리표시자 목록 (UI 안내용)
    public Map<String, List<String>> placeholders() {
        return StagedPrompts.PLACEHOLDERS;
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("프롬프트 템플릿을 읽을 수 없습니다: " + resource, e);
        }
    }
}
