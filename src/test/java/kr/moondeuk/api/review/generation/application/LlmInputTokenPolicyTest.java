package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.TokenCountPreview;
import kr.moondeuk.api.review.generation.exception.LlmDocumentSizeLimitExceededException;
import kr.moondeuk.api.review.generation.exception.LlmInputTokenLimitExceededException;
import kr.moondeuk.api.review.generation.exception.SourceParseException;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LlmInputTokenPolicyTest {

    private static final String FILE = "file-1";
    private static final String MODEL = "us.anthropic.claude-sonnet-4-5-20250929-v1:0";
    private static final int LIMIT = 100_000;
    private static final long DOC_LIMIT = 4_718_592L;

    private TokenCountPreviewService previewService;
    private ContentRepository contentRepository;
    private Content content;
    private LlmInputTokenPolicy policy;

    @BeforeEach
    void setUp() {
        previewService = mock(TokenCountPreviewService.class);
        contentRepository = mock(ContentRepository.class);
        content = mock(Content.class);
        when(content.getId()).thenReturn(FILE);
        when(content.getName()).thenReturn("report.docx");
        policy = new LlmInputTokenPolicy(previewService, contentRepository, LIMIT, DOC_LIMIT);
    }

    @Nested
    class 입력_토큰_검사 {

        @Test
        void 총_토큰이_상한과_같으면_통과한다() {
            // given — 텍스트+이미지 합이 정확히 상한
            when(previewService.countGenerationInput(content))
                    .thenReturn(new TokenCountPreview(MODEL, LIMIT - 10, 10));

            // when & then
            assertThatCode(() -> policy.check(content)).doesNotThrowAnyException();
        }

        @Test
        void 총_토큰이_상한보다_1_크면_파일_정보와_함께_거부한다() {
            // given
            when(previewService.countGenerationInput(content))
                    .thenReturn(new TokenCountPreview(MODEL, LIMIT - 9, 10));

            // when & then
            assertThatThrownBy(() -> policy.check(content))
                    .isInstanceOfSatisfying(LlmInputTokenLimitExceededException.class, e -> {
                        assertThat(e.fileId()).isEqualTo(FILE);
                        assertThat(e.actualTokens()).isEqualTo(LIMIT + 1);
                        assertThat(e.limitTokens()).isEqualTo(LIMIT);
                    });
        }

        @Test
        void 계산_실패는_삼키지_않고_그대로_전파한다() {
            // given — fail-closed: 계산 못 하면 생성도 못 한다
            when(previewService.countGenerationInput(content)).thenThrow(
                    new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE, "provider 장애"));

            // when & then
            assertThatThrownBy(() -> policy.check(content)).isInstanceOf(TokenCountException.class);
        }

        @Test
        void 문서_해석_실패는_파일_정보를_담은_SourceParseException으로_바꿔_던진다() {
            // given — 손상·비밀번호 보호 문서는 사용자 입력 문제라 provider 장애와 다른 코드로 안내한다
            TokenCountException cause = new TokenCountException(
                    TokenCountException.FailureType.INVALID_MEDIA, "미디어를 해석하지 못했습니다.");
            when(previewService.countGenerationInput(content)).thenThrow(cause);

            // when & then
            assertThatThrownBy(() -> policy.check(content))
                    .isInstanceOf(SourceParseException.class)
                    .hasCause(cause)
                    .satisfies(e -> {
                        SourceParseException ex = (SourceParseException) e;
                        assertThat(ex.fileId()).isEqualTo(FILE);
                        assertThat(ex.fileName()).isEqualTo("report.docx");
                    });
        }

        @Test
        void 계산_provider의_입력_초과_거절은_거절_응답의_토큰_수로_상한_초과_예외로_바꿔_던진다() {
            // given — CountTokens 가 "너무 길다"며 거절(DEV-552): 계산조차 안 되는 입력은 모델에도 못 넣는다
            TokenCountException cause = TokenCountException.inputTooLong(
                    "문서가 토큰 계산 한도를 초과했습니다.", 2_284_862, new RuntimeException("prompt is too long"));
            when(previewService.countGenerationInput(content)).thenThrow(cause);

            // when & then
            assertThatThrownBy(() -> policy.check(content))
                    .isInstanceOfSatisfying(LlmInputTokenLimitExceededException.class, e -> {
                        assertThat(e.fileId()).isEqualTo(FILE);
                        assertThat(e.actualTokens()).isEqualTo(2_284_862);
                        assertThat(e.limitTokens()).isEqualTo(LIMIT);
                    });
        }

        @Test
        void 입력_초과_거절은_토큰_수가_상한_이하여도_거부한다() {
            // given — 상한이 모델 한도보다 크게 설정된 경우: 비교 없이 무조건 초과로 본다(CONTEXT.md LlmInputTokenLimit)
            when(previewService.countGenerationInput(content)).thenThrow(
                    TokenCountException.inputTooLong("문서가 토큰 계산 한도를 초과했습니다.", LIMIT - 1, null));

            // when & then
            assertThatThrownBy(() -> policy.check(content))
                    .isInstanceOfSatisfying(LlmInputTokenLimitExceededException.class,
                            e -> assertThat(e.actualTokens()).isEqualTo(LIMIT - 1));
        }

        @Test
        void 미지원_입력_실패는_TokenCountException_그대로_전파한다() {
            // given — 우리 조립이 미지원 블록을 만든 것이라 사용자 파일 문제가 아니다
            when(previewService.countGenerationInput(content)).thenThrow(
                    new TokenCountException(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT, "미지원"));

            // when & then
            assertThatThrownBy(() -> policy.check(content)).isInstanceOf(TokenCountException.class);
        }

        @Test
        void 문서_바이트가_상한과_같으면_예외_없이_반환한다() {
            // given — 4.5MB 정확히는 Bedrock Converse 문서당 한도 안이다
            when(content.getFileSize()).thenReturn(DOC_LIMIT);

            // when & then
            assertThatCode(() -> policy.checkDocumentBytes(content)).doesNotThrowAnyException();
        }

        @Test
        void 문서_바이트가_상한보다_1_크면_거부한다() {
            // given — 이미지 위주 문서는 토큰 게이트를 통과해도 provider 가 거부하므로 바이트로 먼저 막는다 (DEV-422)
            when(content.getFileSize()).thenReturn(DOC_LIMIT + 1);

            // when & then
            assertThatThrownBy(() -> policy.checkDocumentBytes(content))
                    .isInstanceOfSatisfying(LlmDocumentSizeLimitExceededException.class, e -> {
                        assertThat(e.actualBytes()).isEqualTo(DOC_LIMIT + 1);
                        assertThat(e.limitBytes()).isEqualTo(DOC_LIMIT);
                    });
        }

        @Test
        void 상한값을_그대로_노출한다() {
            // when & then
            assertThat(policy.maxInputTokens()).isEqualTo(LIMIT);
            assertThat(policy.maxDocumentBytes()).isEqualTo(DOC_LIMIT);
        }
    }

    @Nested
    class 측정값_기록 {

        @Test
        void 총_토큰이_상한과_같아_통과하면_측정값을_기록한다() {
            // given
            when(previewService.countGenerationInput(content))
                    .thenReturn(new TokenCountPreview(MODEL, LIMIT - 10, 10));

            // when
            policy.check(content);

            // then
            verify(contentRepository).updateLlmInputTokens(FILE, LIMIT);
        }

        @Test
        void 상한_초과로_거부해도_측정값을_기록한다() {
            // given — 거부된 문서의 크기가 상한 조정 근거로 가장 중요하다
            when(previewService.countGenerationInput(content))
                    .thenReturn(new TokenCountPreview(MODEL, LIMIT - 9, 10));

            // when & then
            assertThatThrownBy(() -> policy.check(content)).isInstanceOf(LlmInputTokenLimitExceededException.class);
            verify(contentRepository).updateLlmInputTokens(FILE, LIMIT + 1);
        }

        @Test
        void 입력_초과_거절이면_거절_응답의_토큰_수를_기록한다() {
            // given
            when(previewService.countGenerationInput(content)).thenThrow(
                    TokenCountException.inputTooLong("문서가 토큰 계산 한도를 초과했습니다.", 2_284_862, null));

            // when & then
            assertThatThrownBy(() -> policy.check(content)).isInstanceOf(LlmInputTokenLimitExceededException.class);
            verify(contentRepository).updateLlmInputTokens(FILE, 2_284_862);
        }

        @Test
        void 문서_해석_실패면_기록하지_않는다() {
            // given — 숫자가 없으면 기존 값을 건드리지 않는다
            when(previewService.countGenerationInput(content)).thenThrow(
                    new TokenCountException(TokenCountException.FailureType.INVALID_MEDIA, "미디어를 해석하지 못했습니다."));

            // when & then
            assertThatThrownBy(() -> policy.check(content)).isInstanceOf(SourceParseException.class);
            verifyNoInteractions(contentRepository);
        }

        @Test
        void provider_장애면_기록하지_않는다() {
            // given
            when(previewService.countGenerationInput(content)).thenThrow(
                    new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE, "provider 장애"));

            // when & then
            assertThatThrownBy(() -> policy.check(content)).isInstanceOf(TokenCountException.class);
            verifyNoInteractions(contentRepository);
        }

        @Test
        void 기록에_실패하면_예외를_그대로_전파한다() {
            // given — 중요 데이터라 기록 없이 생성하지 않는다(과금·잡 생성 전에 요청 실패)
            when(previewService.countGenerationInput(content))
                    .thenReturn(new TokenCountPreview(MODEL, 1_000, 0));
            DataAccessResourceFailureException failure = new DataAccessResourceFailureException("DB 장애");
            doThrow(failure).when(contentRepository).updateLlmInputTokens(FILE, 1_000);

            // when & then
            assertThatThrownBy(() -> policy.check(content)).isSameAs(failure);
        }
    }

    @Nested
    class 설정값_검증 {

        @Test
        void 상한이_0이면_생성_시_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> new LlmInputTokenPolicy(previewService, contentRepository, 0, DOC_LIMIT))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 상한이_음수면_생성_시_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> new LlmInputTokenPolicy(previewService, contentRepository, -1, DOC_LIMIT))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 문서_바이트_상한이_0_이하면_생성_시_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> new LlmInputTokenPolicy(previewService, contentRepository, LIMIT, 0))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new LlmInputTokenPolicy(previewService, contentRepository, LIMIT, -1))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
