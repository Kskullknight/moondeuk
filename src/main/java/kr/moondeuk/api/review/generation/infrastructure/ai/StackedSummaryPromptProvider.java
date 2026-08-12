package kr.moondeuk.api.review.generation.infrastructure.ai;

import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

// 롤링 요약(적층) 프롬프트 — DEV-415 실험 전용. 템플릿은 resources/prompts/ 소속 (QuizPromptProvider 컨벤션).
// 특정 모델 전제 없이 작성한다 (OSS 요약 모델 5종 공용, 설계 문서 §4).
// 길이 정책(2026-08-12 변경): 요약은 생성 입력이 아니라 경계 신호·맥락 운반용이므로 손실 압축한다 —
// 호출자가 준 목표 길이(두 입력의 평균)에 맞추도록 지시해 요약이 청크 크기 수준을 유지하게 한다.
// 토큰 마진 초과 시에만 compressUserPrompt로 재압축한다 (설계 문서 §2).
@Component
public class StackedSummaryPromptProvider {

    private final String systemPrompt;
    private final String firstTemplate;
    private final String rollingTemplate;
    private final String compressTemplate;
    private final String allocateSystemPrompt;
    private final String allocateUserTemplate;
    private final String keywordsTemplate;
    private final String generationContextTemplate;

    public StackedSummaryPromptProvider(
            @Value("classpath:prompts/stacked-summary-system.st") Resource systemResource,
            @Value("classpath:prompts/stacked-summary-first.st") Resource firstResource,
            @Value("classpath:prompts/stacked-summary-rolling.st") Resource rollingResource,
            @Value("classpath:prompts/stacked-summary-compress.st") Resource compressResource,
            @Value("classpath:prompts/stacked-allocate-system.st") Resource allocateSystemResource,
            @Value("classpath:prompts/stacked-allocate-user.st") Resource allocateUserResource,
            @Value("classpath:prompts/stacked-keywords-user.st") Resource keywordsResource,
            @Value("classpath:prompts/stacked-generation-context.st") Resource generationContextResource) {
        this.systemPrompt = read(systemResource);
        this.firstTemplate = read(firstResource);
        this.rollingTemplate = read(rollingResource);
        this.compressTemplate = read(compressResource);
        this.allocateSystemPrompt = read(allocateSystemResource);
        this.allocateUserTemplate = read(allocateUserResource);
        this.keywordsTemplate = read(keywordsResource);
        this.generationContextTemplate = read(generationContextResource);
    }

    public String systemPrompt() {
        return systemPrompt;
    }

    // 세그먼트 시작 청크의 단독 요약 — 두 청크를 붙여 요약하지 않는다 (2026-08-12 구조 변경)
    public String firstUserPrompt(String chunk, int targetChars) {
        return new PromptTemplate(firstTemplate).render(Map.of(
                "chunk", chunk, "targetChars", targetChars));
    }

    public String rollingUserPrompt(String previousSummary, String nextChunk, int targetChars) {
        return new PromptTemplate(rollingTemplate).render(Map.of(
                "previousSummary", previousSummary, "nextChunk", nextChunk, "targetChars", targetChars));
    }

    public String compressUserPrompt(String summary) {
        return new PromptTemplate(compressTemplate).render(Map.of("summary", summary));
    }

    public String allocateSystemPrompt() {
        return allocateSystemPrompt;
    }

    // 세그먼트별 요약을 번호와 함께 나열 — 배분 응답의 segment 번호와 대응
    public String allocateUserPrompt(List<String> segmentSummaries, int totalBudget) {
        return new PromptTemplate(allocateUserTemplate).render(Map.of(
                "budget", totalBudget, "segments", numberedSegments(segmentSummaries)));
    }

    // 생성 호출에 덧붙이는 문서 전체 개요 — 세그먼트 원문만 보는 생성 모델에 전역 맥락을 복원한다
    // (출제 대상은 여전히 첨부 원문뿐임을 명시. 다른 세그먼트 개념의 중복 출제 방지 겸용)
    public String generationContext(List<String> segmentSummaries, int currentSegment) {
        return new PromptTemplate(generationContextTemplate).render(Map.of(
                "current", currentSegment, "segments", numberedSegments(segmentSummaries)));
    }

    private static String numberedSegments(List<String> segmentSummaries) {
        StringBuilder segments = new StringBuilder();
        for (int i = 0; i < segmentSummaries.size(); i++) {
            segments.append("[세그먼트 ").append(i + 1).append("]\n")
                    .append(segmentSummaries.get(i)).append("\n\n");
        }
        return segments.toString().strip();
    }

    // 세그먼트 생성 호출에 덧붙이는 키워드 지시 — 키워드당 1문제, 문항 수는 이 지시가 우선
    public String keywordInstruction(List<String> keywords) {
        return new PromptTemplate(keywordsTemplate).render(Map.of(
                "count", keywords.size(), "keywords", String.join(", ", keywords)));
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("프롬프트 템플릿을 읽을 수 없습니다: " + resource, e);
        }
    }
}
