package kr.moondeuk.api.shared.exception;

import kr.moondeuk.api.content.exception.FileSizeLimitExceededException;
import kr.moondeuk.api.content.exception.NotionPageSizeLimitExceededException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private static final long LIMIT = 4_718_592L;

    private final GlobalExceptionHandler sut = new GlobalExceptionHandler();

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
}
