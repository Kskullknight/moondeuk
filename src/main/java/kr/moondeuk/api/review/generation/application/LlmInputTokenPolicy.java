package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.TokenCountPreview;
import kr.moondeuk.api.review.generation.exception.LlmDocumentSizeLimitExceededException;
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
// 바이트 상한도 같이 본다(DEV-422): 이 정책은 통째(WHOLE_FILE) 경로 파일에만 걸리고, 통째 전송은 Bedrock Converse
// 문서당 한도(4.5MB)를 받으므로 토큰과 별개로 문서 바이트도 검사한다. 업로드 한도(30MB)와 독립된 축이다.
// 잰 토큰 수는 판정 전에 파일에 기록한다(DEV-606) — 통과·거부 모두, 숫자가 없는 계산 실패만 빼고. 기록 실패는 삼키지 않는다.
// 측정(수 초) 중 같은 노션 페이지를 다시 가져오면 이전 내용의 값이 새 내용 행에 남을 수 있다 — 재가져오기는 S3 키를
// 그대로 두고 객체만 덮어써 URL·크기로는 구분할 수 없다. 드물고 다음 생성 요청 때 고쳐지므로 위 TOCTOU 와 같이 수용한다.
@Component
public class LlmInputTokenPolicy {

    private final TokenCountPreviewService tokenCountPreviewService;
    private final ContentRepository contentRepository;
    private final int maxInputTokens;
    private final long maxDocumentBytes;

    public LlmInputTokenPolicy(TokenCountPreviewService tokenCountPreviewService,
                               ContentRepository contentRepository,
                               @Value("${app.ai.llm.max-input-tokens}") int maxInputTokens,
                               @Value("${app.ai.llm.max-document-bytes}") long maxDocumentBytes) {
        if (maxInputTokens <= 0) {
            throw new IllegalArgumentException("app.ai.llm.max-input-tokens는 1 이상이어야 합니다: " + maxInputTokens);
        }
        if (maxDocumentBytes <= 0) {
            throw new IllegalArgumentException(
                    "app.ai.llm.max-document-bytes는 1 이상이어야 합니다: " + maxDocumentBytes);
        }
        this.tokenCountPreviewService = tokenCountPreviewService;
        this.contentRepository = contentRepository;
        this.maxInputTokens = maxInputTokens;
        this.maxDocumentBytes = maxDocumentBytes;
    }

    public int maxInputTokens() {
        return maxInputTokens;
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

    // 상한과 같은 값은 허용 — 초과는 strict >. 소유권 검증은 호출자 책임.
    // 문서 해석 실패(INVALID_MEDIA)만 파일 문제로 바꿔 던진다 — provider 장애·미지원 입력은 우리/외부 문제라 그대로 둔다.
    // provider 가 "너무 길다"며 계산을 거절(INPUT_TOO_LONG)하면 상한과 비교하지 않고 무조건 상한 초과로 본다 —
    // 계산조차 거절된 입력은 모델에도 못 넣는다(DEV-552). actual 은 거절 응답의 토큰 수(+이미지 토큰)다.
    // 문서 전체 토큰 상한(DEV-447)은 경로와 무관하게 전 파일에 적용된다(2026-09-14 결정).
    public void check(Content content) {
        TokenCountPreview count;
        try {
            count = tokenCountPreviewService.countGenerationInput(content);
        } catch (TokenCountException e) {
            if (e.failureType() == TokenCountException.FailureType.INVALID_MEDIA) {
                throw new SourceParseException(content.getId(), content.getName(), e);
            }
            if (e.failureType() == TokenCountException.FailureType.INPUT_TOO_LONG) {
                contentRepository.updateLlmInputTokens(content.getId(), e.inputTokens());
                throw new LlmInputTokenLimitExceededException(content.getId(), e.inputTokens(), maxInputTokens);
            }
            throw e;
        }
        contentRepository.updateLlmInputTokens(content.getId(), count.totalTokens());
        if (count.totalTokens() > maxInputTokens) {
            throw new LlmInputTokenLimitExceededException(content.getId(), count.totalTokens(), maxInputTokens);
        }
    }
}
