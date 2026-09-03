package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.application.dto.TokenCountPreview;
import kr.moondeuk.api.review.generation.exception.LlmInputTokenLimitExceededException;
import kr.moondeuk.api.review.generation.exception.SourceParseException;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// LLM 입력 토큰 상한 정책(DEV-447): 퀴즈 생성 시작 시 파일별 입력 토큰(system 프롬프트+문서+이미지)이
// 상한을 넘으면 거부한다. 업로드 바이트 상한(UploadLimitPolicy)과 독립된 축이다.
// 계산은 미리보기 서비스와 같은 조립을 쓰고(이중 조립 방지), 계산 실패(TokenCountException)는 삼키지 않는다 —
// 계산 못 하면 생성도 못 한다(fail-closed). 계산 서비스를 주입받으므로 domain이 아닌 application에 둔다.
// 기준값은 설정으로만 주입한다 — 0 이하로 잘못 주입되면 전 생성이 거부되므로 부팅 시점에 실패시킨다.
// 재는 것은 호출 시점의 S3 객체다. 잡 실행 전 재업로드로 내용이 바뀌는 간극(TOCTOU)은 수용한다 —
// 재업로드도 같은 업로드 바이트 상한을 통과한 내용이라 폭발적 초과는 불가능하다.
@Component
public class LlmInputTokenPolicy {

    private final TokenCountPreviewService tokenCountPreviewService;
    private final int maxInputTokens;

    public LlmInputTokenPolicy(TokenCountPreviewService tokenCountPreviewService,
                               @Value("${app.ai.llm.max-input-tokens}") int maxInputTokens) {
        if (maxInputTokens <= 0) {
            throw new IllegalArgumentException("app.ai.llm.max-input-tokens는 1 이상이어야 합니다: " + maxInputTokens);
        }
        this.tokenCountPreviewService = tokenCountPreviewService;
        this.maxInputTokens = maxInputTokens;
    }

    public int maxInputTokens() {
        return maxInputTokens;
    }

    // 상한과 같은 값은 허용 — 초과는 strict >. 소유권 검증은 호출자 책임.
    // 문서 해석 실패(INVALID_MEDIA)만 파일 문제로 바꿔 던진다 — provider 장애·미지원 입력은 우리/외부 문제라 그대로 둔다.
    public void check(Content content) {
        TokenCountPreview count;
        try {
            count = tokenCountPreviewService.countGenerationInput(content);
        } catch (TokenCountException e) {
            if (e.failureType() == TokenCountException.FailureType.INVALID_MEDIA) {
                throw new SourceParseException(content.getId(), content.getName(), e);
            }
            throw e;
        }
        if (count.totalTokens() > maxInputTokens) {
            throw new LlmInputTokenLimitExceededException(content.getId(), count.totalTokens(), maxInputTokens);
        }
    }
}
