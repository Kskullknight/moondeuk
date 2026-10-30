package kr.moondeuk.api.review.generation.infrastructure.ai;

import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

import java.util.List;

// 모든 호출은 모델 ID 를 받는다 — RoutingLlmClient 가 접두사("openai:")로 벤더를 정한다. 숨은 기본 모델은 없다 (DEV-596).
// 운영 역할별 모델은 application.GenerationModels·PdfTranscriptionService 가, 워크벤치는 PipelineContext 가 정해 넘긴다.
public interface LlmClient {

    // 문서 통째 생성(WHOLE_FILE·PDF 슬라이스) — 문서(S3 URL)를 첨부하고, 노션이면 이미지도 함께 싣는다. query 는 추가 요구사항(문항 수 지시 등).
    List<QuizCommand> generateQuizCommands(String modelId, QuizSourceDocument source, String query);

    // DEV-415 적층 실험용 — 지정 모델로 평문 요약 1회. 응답 텍스트를 그대로 반환한다.
    // maxOutputTokens는 목표 길이에서 유도된 호출별 하드캡 — 길이 지시를 무시하는 모델의 폭주 차단.
    String summarize(String modelId, String systemPrompt, String userPrompt, int maxOutputTokens);

    // 메모리 상 마크다운에서 v4와 동일 프롬프트·스키마로 생성. keywordInstruction 이 null 이면 통째 생성,
    // 있으면 사용자 프롬프트 뒤에 덧붙인다(클러스터·세그먼트의 키워드·문항 수 지시).
    List<QuizCommand> generateQuizCommandsFromMarkdown(String modelId, String markdown, String keywordInstruction);

    // 세그먼트 중요도 평가 — 반환은 세그먼트 순서(1..segmentCount)로 정렬·보정된 목록(응답에 없는 번호는 weight 0).
    List<SegmentImportance> rateSegments(String modelId, String systemPrompt, String userPrompt, int segmentCount);

    // 클러스터(DEV-417) — 문서 전문에서 학습 목표 요약과 핵심 개념 목록을 구조화 출력으로 추출 (개념 수 = 클러스터 k 후보).
    ConceptExtraction extractConcepts(String modelId, String systemPrompt, String userPrompt);

    // PDF 텍스트 변환(DEV-422) — 문서 URL(S3)의 PDF 를 문서 블록으로 첨부해 텍스트를 받는다. 구조화 출력 없음.
    // 텍스트 블록이 없으면 빈 문자열. 출력이 상한에 잘리면 잘린 대로 반환(호출자가 로그로 관측).
    String transcribeDocument(String modelId, String documentUrl, String systemPrompt, String userPrompt,
                              int maxOutputTokens);

    // 전사(워크벤치 단계 파이프라인) — transcribeDocument 와 같은 호출이되 전사됨 페이지를 응답 위치와 함께 돌려준다. 호출자가 창의
    // 시작 페이지에 위치를 더해 실제 쪽수를 붙인다. 기본 구현은 전사본을 구분자로 다시 나눠 순서를 위치로 쓴다(빠진 페이지는 모름) —
    // 벤더 클라이언트는 응답 위치를 그대로 쓰도록 재정의한다. 운영 경로는 transcribeDocument 만 쓴다.
    default LlmResponseParser.TranscribedDocument transcribeDocumentPages(String modelId, String documentUrl,
                                                                         String systemPrompt, String userPrompt,
                                                                         int maxOutputTokens) {
        return new LlmResponseParser.TranscribedDocument(LlmResponseParser.pagesOf(transcribeDocument(modelId,
                documentUrl, systemPrompt, userPrompt, maxOutputTokens)), -1);
    }

    // 폴더 제목 생성(DEV-567) — 퀴즈 질문 목록에서 자료 주제 제목 하나를 구조화 출력으로 받는다.
    String generateFolderTitle(String modelId, String systemPrompt, String userPrompt);

    // 벤더 공용 구조화 JSON 1회 호출(워크벤치 개념 단위 실험) — 주어진 JSON 스키마(LlmSchemas 상수)로 강제한 응답 본문을
    // 그대로 돌려준다. 파싱은 호출자가 한다 — 운영 생성 경로의 스키마·파서를 건드리지 않고 실험용 스키마를 바꿔 끼우기 위함.
    // 텍스트 블록이 없으면(출력 상한 절단 등) QuizJsonParseException. 재시도·동시성 제한은 다른 호출과 같다.
    String completeStructured(String modelId, String systemPrompt, String userPrompt, String schemaName,
                              String schemaJson, int maxOutputTokens);
}
