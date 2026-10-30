package kr.moondeuk.api.review.generation.application.staged;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;


// 단계 파이프라인 기본 프롬프트 — 콘솔이 GET /defaults 로 받아 textarea 초기값으로 쓰고, 요청에서 비운 항목을 채우는 원문.
// 전사 시스템은 운영 템플릿에 쪽 번호(page)·빈 페이지도 항목으로 넣으라는 지시를 더한 전용 .st(사용자는 운영 템플릿 그대로), 개념은 지식 노드 지시문을 이 파이프라인 응답 형식(learningGoal·concepts)에 맞춘 전용 .st, 생성 시스템은
// 워크벤치 v5(quiz-system-v5.st), 생성·필터 사용자 프롬프트는 이 파이프라인 전용 .st(필터는 완화된 규칙표 판정), 필터 시스템은 JSON
// 전용 공용 문구(cluster-extract-system.st). 2026-10-16 실험 설정(run staged-050c58cd)을 기본값으로 옮겼다.
// 템플릿은 StringTemplate 으로 렌더링하지 않고 PromptText 로 {name} 만 치환하므로 본문에 다른 중괄호가 있어도 된다.
@Component
public class StagedPromptDefaults {

    private final StagedPrompts defaults;

    public StagedPromptDefaults(
            @Value("classpath:prompts/staged-transcribe-system.st") Resource transcribeSystemResource,
            @Value("classpath:prompts/pdf-transcribe-user.st") Resource transcribeUserResource,
            @Value("classpath:prompts/staged-concept-system.st") Resource conceptSystemResource,
            @Value("classpath:prompts/staged-concept-user.st") Resource conceptUserResource,
            @Value("classpath:prompts/quiz-system-v5.st") Resource generateSystemResource,
            @Value("classpath:prompts/staged-generate-user.st") Resource generateUserResource,
            @Value("classpath:prompts/cluster-extract-system.st") Resource filterSystemResource,
            @Value("classpath:prompts/staged-filter-user.st") Resource filterUserResource) {
        this.defaults = new StagedPrompts(
                read(transcribeSystemResource),
                read(transcribeUserResource),
                read(conceptSystemResource),
                read(conceptUserResource),
                read(generateSystemResource),
                read(generateUserResource),
                read(filterSystemResource),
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
