package kr.moondeuk.api.shared.exception;

import io.sentry.IScopes;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.content.exception.FileSizeLimitExceededException;
import kr.moondeuk.api.content.exception.NotionImageRelocationException;
import kr.moondeuk.api.content.exception.NotionPageSizeLimitExceededException;
import kr.moondeuk.api.content.exception.S3ReadException;
import kr.moondeuk.api.content.exception.SourceConversionException;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.exception.FairUseExceededException;
import kr.moondeuk.api.review.generation.exception.PdfParseException;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.exception.QuizGenerationJobNotFoundException;
import kr.moondeuk.api.review.generation.exception.SourceParseException;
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
    class 생성_중_폴더 {

        @Test
        void 생성_중_폴더_편집은_409_FOLDER_GENERATING_과_잡_ID_로_응답한다() {
            // given — 앱은 code 로 분기하고 jobId 로 진행률을 이어서 본다(DEV-694)
            var e = new kr.moondeuk.api.review.quiz.exception.QuizFolderGeneratingException("folder-1", "job-1");

            // when
            ProblemDetail problem = sut.handleQuizFolderGenerating(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
            assertThat(problem.getProperties()).containsEntry("code", "FOLDER_GENERATING")
                    .containsEntry("jobId", "job-1");
        }
    }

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
            // given — 손상·PDF 아닌 바이트·사용자 비밀번호 문서(비밀번호 없이 열리지 않음)가 모두 이 예외로 온다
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

    // 토큰 상한 거절(LLM_INPUT_TOKEN_EXCEEDED)은 2026-10 개편으로 철폐 — 유일한 생성량 가드는 일일 공정사용이다.
    @Nested
    class 일일_공정사용_초과 {

        @Test
        void 공정사용_초과는_429와_한도_사용량_요청량을_담아_FAIR_USE_EXCEEDED로_응답한다() {
            // given — 한도 50, 금일 48파일 사용, 3파일 추가 요청
            FairUseExceededException e = new FairUseExceededException(50, 48, 3);

            // when
            ProblemDetail problem = sut.handleFairUseExceeded(e);

            // then — 정상 사용자는 닿지 않는 남용 방어선이라 429 로 구분한다
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
            assertThat(problem.getProperties()).containsEntry("code", "FAIR_USE_EXCEEDED");
            assertThat(problem.getProperties()).containsEntry("limit", 50);
            assertThat(problem.getProperties()).containsEntry("used", 48);
            assertThat(problem.getProperties()).containsEntry("requested", 3);
            assertThat(problem.getDetail()).isEqualTo(e.getMessage());
        }
    }

    // 업로드 완료 시점의 변환 실패(ppt 렌더링)는 사용자 파일 문제 → 400·fileName. 원본 읽기 실패는 인프라 결함 → 502·Sentry.
    @Nested
    class 변환_실패_응답 {

        @Test
        void 슬라이드_변환_실패는_400과_파일명을_담은_SOURCE_CONVERSION_FAILED로_응답한다() {
            // given
            SourceConversionException origin = new SourceConversionException(FileType.PPTX, "렌더링 실패", new RuntimeException("corrupt"));
            SourceConversionException e = new SourceConversionException(origin, "강의.pptx");

            // when
            ProblemDetail problem = sut.handleSourceConversionFailed(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
            assertThat(problem.getProperties()).containsEntry("code", "SOURCE_CONVERSION_FAILED");
            assertThat(problem.getProperties()).containsEntry("fileName", "강의.pptx");
            assertThat(problem.getDetail()).isEqualTo(e.getMessage());
            verifyNoInteractions(sentry);
        }

        @Test
        void 원본_객체_읽기_실패는_502_STORAGE_FAILED로_응답하고_센트리에_보고한다() {
            // given
            S3ReadException e = new S3ReadException("member/m1/file/c1-강의.pptx", new RuntimeException("NoSuchKey"));

            // when
            ProblemDetail problem = sut.handleS3ReadFailed(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY.value());
            assertThat(problem.getProperties()).containsEntry("code", "STORAGE_FAILED");
            verify(sentry).captureException(e);
        }
    }

    // 사용자 파일 문제(손상·비밀번호 보호 문서)는 provider 장애(TOKEN_COUNT_FAILED 502)와 코드를 분리해 "파일 교체" 안내를 가능하게 한다.
    @Nested
    class 문서_해석_실패_응답 {

        @Test
        void 문서_해석_실패는_400과_파일_정보를_담은_SOURCE_PARSE_FAILED로_응답한다() {
            // given
            TokenCountException cause = new TokenCountException(
                    TokenCountException.FailureType.INVALID_MEDIA, "미디어를 해석하지 못했습니다.");
            SourceParseException e = new SourceParseException("file-1", "report.docx", cause);

            // when
            ProblemDetail problem = sut.handleSourceParseFailed(e);

            // then
            assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
            assertThat(problem.getProperties()).containsEntry("code", "SOURCE_PARSE_FAILED");
            assertThat(problem.getProperties()).containsEntry("fileId", "file-1");
            assertThat(problem.getProperties()).containsEntry("fileName", "report.docx");
            assertThat(problem.getDetail()).isEqualTo(e.getMessage());
            verifyNoInteractions(sentry);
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
