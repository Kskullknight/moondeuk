package kr.moondeuk.api.shared.exception;

import io.sentry.IScopes;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.content.exception.FileSizeLimitExceededException;
import kr.moondeuk.api.content.exception.NotionImageRelocationException;
import kr.moondeuk.api.content.exception.NotionPageSizeLimitExceededException;
import kr.moondeuk.api.review.generation.exception.LlmInputTokenLimitExceededException;
import kr.moondeuk.api.review.generation.exception.PdfParseException;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.exception.QuizGenerationJobNotFoundException;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class GlobalExceptionHandlerTest {

    private static final long LIMIT = 4_718_592L;

    private final IScopes sentry = mock(IScopes.class);
    private final GlobalExceptionHandler sut = new GlobalExceptionHandler(Optional.of(sentry));

    // 크기 초과 예외는 소스별 하위 클래스로 나뉘지만 응답 계약은 하나다.
    // 하위 예외가 늘어도 부모 타입 핸들러가 잡아 같은 code로 나가야 한다.
    @Nested
    class 크기_초과_응답 {

        @Test
        void 파일_크기_초과는_공통_코드와_기준값_초과값을_담아_400으로_응답한다() {
            // given
            FileSizeLimitExceededException e = new FileSizeLimitExceededException(LIMIT + 1, LIMIT);

            // when
            ProblemDetail problem = sut.handleSourceSizeExceeded(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
            assertThat(problem.getProperties()).containsEntry("code", "SOURCE_SIZE_EXCEEDED");
            assertThat(problem.getProperties()).containsEntry("limit", LIMIT);
            assertThat(problem.getProperties()).containsEntry("actual", LIMIT + 1);
            assertThat(problem.getDetail()).isEqualTo(e.getMessage());
        }

        @Test
        void 노션_페이지_크기_초과도_같은_코드로_응답한다() {
            // given
            NotionPageSizeLimitExceededException e = new NotionPageSizeLimitExceededException(LIMIT + 1, LIMIT);

            // when
            ProblemDetail problem = sut.handleSourceSizeExceeded(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
            assertThat(problem.getProperties()).containsEntry("code", "SOURCE_SIZE_EXCEEDED");
            assertThat(problem.getProperties()).containsEntry("limit", LIMIT);
            assertThat(problem.getProperties()).containsEntry("actual", LIMIT + 1);
            assertThat(problem.getDetail()).isEqualTo(e.getMessage());
        }

        @Test
        void 소스별로_사용자에게_보이는_문구는_다르다() {
            // given
            FileSizeLimitExceededException file = new FileSizeLimitExceededException(LIMIT + 1, LIMIT);
            NotionPageSizeLimitExceededException notionPage = new NotionPageSizeLimitExceededException(LIMIT + 1, LIMIT);

            // when
            String fileDetail = sut.handleSourceSizeExceeded(file).getDetail();
            String notionPageDetail = sut.handleSourceSizeExceeded(notionPage).getDetail();

            // then
            assertThat(fileDetail).startsWith("파일 크기가");
            assertThat(notionPageDetail).startsWith("노션 페이지 크기가");
        }
    }

    // PDF 예외는 원인 단계별로 코드를 나눈다 — 클라이언트가 "파일이 문제"인지 "처리가 문제"인지 구분할 수 있게.
    @Nested
    class PDF_예외_응답 {

        @Test
        void PDF_로드_실패는_전용_코드로_400_응답한다() {
            // given — 손상·PDF 아닌 바이트·암호화 문서(빈 비밀번호 열림 포함)가 모두 이 예외로 온다
            PdfParseException e = new PdfParseException("PDF를 열 수 없습니다");

            // when
            ProblemDetail problem = sut.handlePdfParseFailed(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
            assertThat(problem.getProperties()).containsEntry("code", "PDF_PARSE_FAILED");
            assertThat(problem.getDetail()).isEqualTo(e.getMessage());
        }

        @Test
        void PDF_처리_실패는_로드_실패와_다른_코드로_400_응답한다() {
            // given — 로드는 됐지만 추출·직렬화·저장에서 실패한 경우
            PdfProcessingException e = new PdfProcessingException("부분 PDF 직렬화에 실패했습니다",
                    new RuntimeException("io"));

            // when
            ProblemDetail problem = sut.handlePdfProcessingFailed(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
            assertThat(problem.getProperties()).containsEntry("code", "PDF_PROCESSING_FAILED");
            assertThat(problem.getDetail()).isEqualTo(e.getMessage());
        }
    }

    @Nested
    class LLM_입력_토큰_상한 {

        @Test
        void 상한_초과는_전용_코드와_파일ID_기준값_초과값을_담아_400으로_응답한다() {
            // given
            LlmInputTokenLimitExceededException e =
                    new LlmInputTokenLimitExceededException("file-1", 100_001, 100_000);

            // when
            ProblemDetail problem = sut.handleLlmInputTokenExceeded(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
            assertThat(problem.getProperties()).containsEntry("code", "LLM_INPUT_TOKEN_EXCEEDED");
            assertThat(problem.getProperties()).containsEntry("fileId", "file-1");
            assertThat(problem.getProperties()).containsEntry("limit", 100_000);
            assertThat(problem.getProperties()).containsEntry("actual", 100_001);
            assertThat(problem.getDetail()).isEqualTo(e.getMessage());
        }
    }

    // 502(외부 장애)는 @ExceptionHandler가 처리하는 순간 Sentry 리졸버까지 내려가지 않는다.
    // 그래서 "이건 우리 잘못이 아닌 외부 장애다"라고 판정하는 이 자리에서 직접 보고한다.
    // 사용자 입력 문제(4xx)는 보고하지 않는다 — 전역 캡처로 퇴행하지 않도록 반례도 고정한다.
    @Nested
    class 외부_장애_센트리_보고 {

        @Test
        void 노션_API_실패는_502로_응답하고_센트리에_보고한다() {
            // given
            NotionApiException e = new NotionApiException("노션 검색에 실패했습니다: 503");

            // when
            ProblemDetail problem = sut.handleBadGateway(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY.value());
            verify(sentry).captureException(e);
        }

        @Test
        void 노션_이미지_이관_실패는_502로_응답하고_센트리에_보고한다() {
            // given
            NotionImageRelocationException e = new NotionImageRelocationException(
                    NotionImageRelocationException.REASON_UPLOAD_FAILED, 3, new RuntimeException("s3"));

            // when
            ProblemDetail problem = sut.handleNotionImageRelocationFailed(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY.value());
            verify(sentry).captureException(e);
        }

        @Test
        void 토큰_계산_provider_실패는_502로_응답하고_센트리에_보고한다() {
            // given
            TokenCountException e = new TokenCountException(
                    TokenCountException.FailureType.PROVIDER_FAILURE, "Bedrock 토큰 계산 호출에 실패했습니다.");

            // when
            ProblemDetail problem = sut.handleTokenCountFailed(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY.value());
            verify(sentry).captureException(e);
        }

        @Test
        void 토큰_계산_입력_문제는_400이며_센트리에_보고하지_않는다() {
            // given
            TokenCountException e = new TokenCountException(
                    TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT, "미지원 입력");

            // when
            ProblemDetail problem = sut.handleTokenCountFailed(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
            verifyNoInteractions(sentry);
        }

        @Test
        void 사용자_요청_문제인_404는_센트리에_보고하지_않는다() {
            // given
            QuizGenerationJobNotFoundException e = new QuizGenerationJobNotFoundException("job-1");

            // when
            ProblemDetail problem = sut.handleNotFound(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
            verifyNoInteractions(sentry);
        }
    }
}
