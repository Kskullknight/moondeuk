package kr.moondeuk.api.review.generation.infrastructure.ai;

import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

import java.util.List;

public interface LlmClient {
    List<QuizCommand> generateQuizCommands(QuizSourceDocument source, String query);

    // DEV-415 적층 실험용 — 지정 모델로 평문 요약 1회. 응답 텍스트를 그대로 반환한다.
    // maxOutputTokens는 목표 길이에서 유도된 호출별 하드캡 — 길이 지시를 무시하는 모델의 폭주 차단.
    String summarize(String modelId, String systemPrompt, String userPrompt, int maxOutputTokens);

    // DEV-415 적층 실험용 — 메모리 상 마크다운에서 v4와 동일 프롬프트·스키마로 생성 (생성 모델은 프로덕션 고정).
    List<QuizCommand> generateQuizCommandsFromMarkdown(String markdown);

    // DEV-415 적층 실험용 — 키워드 지시(keywordInstruction)를 덧붙여 세그먼트 원문에서 키워드당 1문제 생성.
    List<QuizCommand> generateQuizCommandsFromMarkdown(String markdown, String keywordInstruction);

    // DEV-415 적층 실험용 — 세그먼트 요약들로 출제 키워드를 전역 배분 (생성 모델 고정, 구조화 출력).
    // 워크벤치(DEV-442) — 생성 모델을 호출마다 지정한다. keywordInstruction은 null 허용(통째 생성).
    List<QuizCommand> generateQuizCommandsFromMarkdown(String generationModelId, String markdown, String keywordInstruction);

    // 세그먼트 중요도 평가 — 반환은 세그먼트 순서(1..segmentCount)로 정렬·보정된 목록(응답에 없는 번호는 weight 0).
    // generationModelId가 null이면 프로덕션 기본 모델.
    List<SegmentImportance> rateSegments(String generationModelId, String systemPrompt, String userPrompt,
                                         int segmentCount);

    // 클러스터 실험(DEV-417) — 문서 전문에서 학습 목표 요약과 핵심 개념 목록을 구조화 출력으로 추출 (개념 수 = 클러스터 k 후보).
    // generationModelId가 null이면 프로덕션 기본 모델.
    ConceptExtraction extractConcepts(String generationModelId, String systemPrompt, String userPrompt);

    // PDF 텍스트 변환(DEV-422) — 문서 URL(S3)의 PDF 를 문서 블록으로 첨부해 텍스트를 받는다. 구조화 출력 없음.
    // 텍스트 블록이 없으면 빈 문자열. 출력이 상한에 잘리면 잘린 대로 반환(호출자가 로그로 관측).
    String transcribeDocument(String modelId, String documentUrl, String systemPrompt, String userPrompt,
                              int maxOutputTokens);

    // 폴더 제목 생성(DEV-567) — 퀴즈 질문 목록에서 자료 주제 제목 하나를 구조화 출력으로 받는다.
    String generateFolderTitle(String modelId, String systemPrompt, String userPrompt);
}
