package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.TokenCountPreview;
import kr.moondeuk.api.review.generation.exception.LlmDocumentSizeLimitExceededException;
import kr.moondeuk.api.review.generation.exception.SourceParseException;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// LLM 입력 토큰 측정(DEV-447 → 2026-10 개편): 퀴즈 생성 시작 시 파일별 입력 토큰(system 프롬프트+문서+이미지)을
// 재서 기록하고 돌려준다. 토큰 비례 과금(CreditPricing)의 분모가 이 값이다.
// 종전의 상한 거절(LLM_INPUT_TOKEN_EXCEEDED)은 철폐됐다 — 토큰 비례 과금에선 잔액이 곧 상한이고,
// 프리미엄은 무제한이다. 초대형 파일은 생성 단계에서 실패할 수 있고 그 경우 실패 파일분이 환불된다.
// 계산은 미리보기 서비스와 같은 조립을 쓰고(이중 조립 방지), 계산 실패(TokenCountException)는 삼키지 않는다 —
// 계산 못 하면 과금도 못 하므로 생성도 못 한다(fail-closed).
// 재는 것은 호출 시점의 S3 객체다. 잡 실행 전 재업로드로 내용이 바뀌는 간극(TOCTOU)은 수용한다 —
// 재업로드도 같은 업로드 바이트 상한을 통과한 내용이라 폭발적 초과는 불가능하다.
// 바이트 상한은 유지한다(DEV-422): 통째(WHOLE_FILE) 경로는 Bedrock Converse 문서당 한도(4.5MB)를 받는
// 기술 제약이라 과금 정책과 무관하게 검사한다. 업로드 한도(30MB)와 독립된 축이다.
// 잰 토큰 수는 파일에 기록한다(DEV-606) — 기록 실패는 삼키지 않는다.
@Component
public class LlmInputTokenPolicy {

    private final TokenCountPreviewService tokenCountPreviewService;
    private final ContentRepository contentRepository;
    private final long maxDocumentBytes;

    public LlmInputTokenPolicy(TokenCountPreviewService tokenCountPreviewService,
                               ContentRepository contentRepository,
                               @Value("${app.ai.llm.max-document-bytes}") long maxDocumentBytes) {
        if (maxDocumentBytes <= 0) {
            throw new IllegalArgumentException(
                    "app.ai.llm.max-document-bytes는 1 이상이어야 합니다: " + maxDocumentBytes);
        }
        this.tokenCountPreviewService = tokenCountPreviewService;
        this.contentRepository = contentRepository;
        this.maxDocumentBytes = maxDocumentBytes;
    }

    public long maxDocumentBytes() {
        return maxDocumentBytes;
    }

    // 문서 바이트 상한(4.5MB, DEV-422) — 통째(WHOLE_FILE) 경로 파일에만 호출된다(호출자: ReviewService).
    // 4.5MB 를 넘는 문서를 CountTokens 에 보내는 낭비·실패를 막기 위해 토큰 계산보다 먼저 본다.
    public void checkDocumentBytes(Content content) {
        if (content.getFileSize() > maxDocumentBytes) {
            throw new LlmDocumentSizeLimitExceededException(content.getId(), content.getFileSize(), maxDocumentBytes);
        }
    }

    // 입력 토큰을 재서 파일에 기록하고 돌려준다. 소유권 검증은 호출자 책임.
    // 문서 해석 실패(INVALID_MEDIA)만 파일 문제로 바꿔 던진다 — provider 장애·미지원 입력은 우리/외부 문제라 그대로 둔다.
    // provider 가 계산을 거절(INPUT_TOO_LONG)하면 거절 응답의 토큰 수를 그대로 쓴다(DEV-552) — 모델 한계를 넘는
    // 입력이라 생성은 실패할 공산이 크지만, 시도 여부는 정책이 아니라 사용자의 몫이고 실패 시 환불된다.
    public int measure(Content content) {
        TokenCountPreview count;
        try {
            count = tokenCountPreviewService.countGenerationInput(content);
        } catch (TokenCountException e) {
            if (e.failureType() == TokenCountException.FailureType.INVALID_MEDIA) {
                throw new SourceParseException(content.getId(), content.getName(), e);
            }
            if (e.failureType() == TokenCountException.FailureType.INPUT_TOO_LONG) {
                contentRepository.updateLlmInputTokens(content.getId(), e.inputTokens());
                return e.inputTokens();
            }
            throw e;
        }
        contentRepository.updateLlmInputTokens(content.getId(), count.totalTokens());
        return count.totalTokens();
    }
}
