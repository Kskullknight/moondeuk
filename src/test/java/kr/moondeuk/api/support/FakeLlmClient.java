package kr.moondeuk.api.support;

import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

import java.util.List;

// 실 AWS 호출 없이 미리 지정한 QuizCommand를 반환한다.
// failNext로 1회 실패를, error로 특정 예외의 반복 실패를 시뮬레이션한다.
public class FakeLlmClient implements LlmClient {

    public List<QuizCommand> commands = List.of(new QuizCommand("DDD란?", "도메인 주도 설계",
            List.of("도메인 주도 설계", "데이터 주도 설계", "절차 지향 설계", "관점 지향 설계")));
    public boolean failNext;
    public RuntimeException error;
    public QuizSourceDocument lastSource;

    // 통째 생성(WHOLE_FILE·PDF 슬라이스) — 어떤 생성 모델로 호출됐는지 기록 (DEV-596)
    public String lastWholeFileModelId;

    @Override
    public List<QuizCommand> generateQuizCommands(String modelId, QuizSourceDocument source, String query) {
        lastWholeFileModelId = modelId;
        lastSource = source;
        if (error != null) {
            throw error;
        }
        if (failNext) {
            failNext = false;
            throw new RuntimeException("LLM 호출 실패");
        }
        return commands;
    }

    // DEV-415 적층 실험용 — 어떤 모델 ID로 호출됐는지 확인할 수 있게 요약문에 모델을 새긴다.
    public String lastSummaryModelId;
    public String lastGeneratedMarkdown;

    @Override
    public String summarize(String modelId, String systemPrompt, String userPrompt, int maxOutputTokens) {
        lastSummaryModelId = modelId;
        if (error != null) {
            throw error;
        }
        return "가짜 요약 (" + modelId + ")";
    }

    public String lastKeywordInstruction;
    public String lastAllocateUserPrompt;
    // 어떤 생성 모델로 호출됐는지 기록 — 운영 경로도 이제 모델을 넘긴다 (DEV-596)
    public String lastGenerationModelId;

    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String generationModelId, String markdown,
                                                              String keywordInstruction) {
        lastGenerationModelId = generationModelId;
        lastGeneratedMarkdown = markdown;
        lastKeywordInstruction = keywordInstruction;
        if (error != null) {
            throw error;
        }
        return commands;
    }

    // 모든 세그먼트 중요도 5 — 코드가 예산을 균등 배분하게 된다
    @Override
    public List<kr.moondeuk.api.review.generation.application.dto.SegmentImportance> rateSegments(
            String generationModelId, String systemPrompt, String userPrompt, int segmentCount) {
        lastGenerationModelId = generationModelId;
        lastAllocateUserPrompt = userPrompt;
        if (error != null) {
            throw error;
        }
        List<kr.moondeuk.api.review.generation.application.dto.SegmentImportance> result = new java.util.ArrayList<>();
        for (int i = 0; i < segmentCount; i++) {
            result.add(new kr.moondeuk.api.review.generation.application.dto.SegmentImportance(i + 1, 5, "가짜 근거"));
        }
        return result;
    }

    // 클러스터 실험(DEV-417) — 개념 3개 고정. 테스트가 extraction을 바꿔 k를 조절한다
    public kr.moondeuk.api.review.generation.application.dto.ConceptExtraction extraction =
            new kr.moondeuk.api.review.generation.application.dto.ConceptExtraction("가짜 학습 목표",
                    List.of("개념1: 정의", "개념2: 정의", "개념3: 정의"));
    public String lastExtractModelId;
    public String lastExtractUserPrompt;

    @Override
    public kr.moondeuk.api.review.generation.application.dto.ConceptExtraction extractConcepts(
            String generationModelId, String systemPrompt, String userPrompt) {
        lastExtractModelId = generationModelId;
        lastExtractUserPrompt = userPrompt;
        if (error != null) {
            throw error;
        }
        return extraction;
    }

    // 구조화 JSON 호출(워크벤치 개념 실험) — 스키마 이름별 등록 응답, 없으면 빈 객체. 호출 순서·프롬프트를 기록한다
    public final java.util.Map<String, java.util.Deque<String>> structuredResponses =
            new java.util.concurrent.ConcurrentHashMap<>();
    public final List<Integer> structuredMaxOutputTokens =
            java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    // 스키마 이름별 예외 큐 — 비어 있지 않으면 응답 대신 하나씩 꺼내 던진다(DEV-630 route 재시도 검증)
    public final java.util.Map<String, java.util.Deque<RuntimeException>> structuredErrors =
            new java.util.concurrent.ConcurrentHashMap<>();
    public final List<String> structuredPrompts = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    // 구조화 호출의 시스템 프롬프트(호출 순) — 단계 파이프라인이 요청 시스템 프롬프트를 그대로 쓰는지 검증
    public final List<String> structuredSystemPrompts =
            java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    // 구조화 호출의 스키마(호출 순) — 단계 파이프라인이 운영 스키마 대신 전용 스키마를 쓰는지 검증
    public final List<String> structuredSchemas = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    @Override
    public String completeStructured(String modelId, String systemPrompt, String userPrompt, String schemaName,
                                     String schemaJson, int maxOutputTokens) {
        structuredPrompts.add(schemaName + "\n" + userPrompt);
        structuredSystemPrompts.add(systemPrompt);
        structuredSchemas.add(schemaJson);
        structuredMaxOutputTokens.add(maxOutputTokens);
        if (error != null) {
            throw error;
        }
        java.util.Deque<RuntimeException> errors = structuredErrors.get(schemaName);
        if (errors != null && !errors.isEmpty()) {
            throw errors.pollFirst();
        }
        java.util.Deque<String> queue = structuredResponses.get(schemaName);
        if (queue == null || queue.isEmpty()) {
            return "{}";
        }
        return queue.size() == 1 ? queue.peekFirst() : queue.pollFirst();
    }

    // PDF 텍스트 변환(DEV-422) — URL 별 등록 텍스트, 없으면 URL 을 새긴 기본 텍스트. 호출 순서·프롬프트를 기록한다
    public final java.util.Map<String, String> transcripts = new java.util.concurrent.ConcurrentHashMap<>();
    public final List<String> transcribedUrls = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    // 호출 순서대로 쌓인다 — 슬라이스 순서와 대응시켜 창별 프롬프트(첫 창=전체, 이후 창=첫 페이지 제외)를 검증한다
    public final List<String> transcribeUserPrompts =
            java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    public volatile String lastTranscribeUserPrompt;
    public final List<String> transcribeModelIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    @Override
    public String transcribeDocument(String modelId, String documentUrl, String systemPrompt, String userPrompt,
                                     int maxOutputTokens) {
        transcribedUrls.add(documentUrl);
        transcribeModelIds.add(modelId);
        transcribeUserPrompts.add(userPrompt);
        lastTranscribeUserPrompt = userPrompt;
        if (error != null) {
            throw error;
        }
        return transcripts.getOrDefault(documentUrl, "변환 텍스트 (" + documentUrl + ")");
    }

    // 워크벤치 전사(쪽 단위) — URL 별 등록 결과(응답 항목 수 포함)가 있으면 그것을, 없으면 기본 구현(전사본을 구분자로 나눔, 항목 수 -1)
    public final java.util.Map<String, kr.moondeuk.api.review.generation.infrastructure.ai.LlmResponseParser.TranscribedDocument>
            transcribedDocuments = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public kr.moondeuk.api.review.generation.infrastructure.ai.LlmResponseParser.TranscribedDocument transcribeDocumentPages(
            String modelId, String documentUrl, String systemPrompt, String userPrompt, int maxOutputTokens) {
        var registered = transcribedDocuments.get(documentUrl);
        if (registered == null) {
            return LlmClient.super.transcribeDocumentPages(modelId, documentUrl, systemPrompt, userPrompt,
                    maxOutputTokens);
        }
        transcribedUrls.add(documentUrl);
        transcribeUserPrompts.add(userPrompt);
        return registered;
    }

    // 폴더 제목 생성(DEV-567) — 지정한 제목을 돌려주고 호출 모델·프롬프트를 기록한다
    public String folderTitle = "가짜 폴더 제목";
    public String lastFolderTitleModelId;
    public String lastFolderTitleUserPrompt;

    @Override
    public String generateFolderTitle(String modelId, String systemPrompt, String userPrompt) {
        lastFolderTitleModelId = modelId;
        lastFolderTitleUserPrompt = userPrompt;
        if (error != null) {
            throw error;
        }
        return folderTitle;
    }
}
