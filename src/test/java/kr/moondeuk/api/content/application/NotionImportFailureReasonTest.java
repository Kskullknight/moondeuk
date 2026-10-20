package kr.moondeuk.api.content.application;

import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.connection.exception.NotionPageIncompleteException;
import kr.moondeuk.api.connection.exception.NotionPageNotFoundException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import kr.moondeuk.api.content.exception.EmptyNotionPageException;
import kr.moondeuk.api.content.exception.NotionImageRelocationException;
import kr.moondeuk.api.content.exception.NotionPageSizeLimitExceededException;
import kr.moondeuk.api.content.exception.S3UploadException;
import kr.moondeuk.api.review.generation.exception.SourceParseException;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NotionImportFailureReasonTest {

    @Nested
    class 연동_예외 {

        @Test
        void 폐기된_연동은_connection_revoked다() {
            // given
            RuntimeException e = new ConnectionRevokedException();

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("connection_revoked");
        }

        @Test
        void 노션_인증_실패는_unauthorized다() {
            // given
            RuntimeException e = new NotionUnauthorizedException();

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("unauthorized");
        }

        @Test
        void 없는_연동은_connection_not_found다() {
            // given
            RuntimeException e = new ConnectionNotFoundException("conn-1");

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("connection_not_found");
        }

        @Test
        void 타인의_연동은_access_denied다() {
            // given
            RuntimeException e = new ConnectionAccessDeniedException();

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("access_denied");
        }
    }

    @Nested
    class 노션_페이지_예외 {

        @Test
        void 없는_페이지는_page_not_found다() {
            // given
            RuntimeException e = new NotionPageNotFoundException("page-1");

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("page_not_found");
        }

        @Test
        void 불완전한_페이지는_notion_page_incomplete다() {
            // given
            RuntimeException e = new NotionPageIncompleteException("page-1", List.of("https://notion.so/x"));

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("notion_page_incomplete");
        }

        @Test
        void 노션_API_오류는_notion_api_error다() {
            // given
            RuntimeException e = new NotionApiException("500");

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("notion_api_error");
        }

        @Test
        void 빈_페이지는_notion_page_empty다() {
            // given
            RuntimeException e = new EmptyNotionPageException("page-1");

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("notion_page_empty");
        }

        @Test
        void 크기_한도_초과는_notion_page_size_exceeded다() {
            // given
            RuntimeException e = new NotionPageSizeLimitExceededException(10, 5);

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("notion_page_size_exceeded");
        }
    }

    @Nested
    class 저장_예외 {

        @Test
        void 이미지_이관_실패는_예외가_가진_reason을_그대로_쓴다() {
            // given
            RuntimeException e = new NotionImageRelocationException(
                    NotionImageRelocationException.REASON_UPLOAD_FAILED, 2, new RuntimeException("cause"));

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("upload_failed");
        }

        @Test
        void S3_업로드_실패는_storage_failed다() {
            // given
            RuntimeException e = new S3UploadException("key", new RuntimeException("cause"));

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("storage_failed");
        }
    }

    // DEV-645 — 가져오기 때 토큰을 잰다. 실패는 API 응답 code 와 같은 이름으로 남긴다.
    @Nested
    class 토큰_측정_예외 {

        @Test
        void 토큰_계산_실패는_token_count_failed다() {
            // given
            RuntimeException e = new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE, "실패");

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("token_count_failed");
        }

        @Test
        void 문서_해석_실패는_source_parse_failed다() {
            // given
            RuntimeException e = new SourceParseException("file-1", "노트", new RuntimeException("깨짐"));

            // when
            String reason = NotionImportFailureReason.of(e);

            // then
            assertThat(reason).isEqualTo("source_parse_failed");
        }
    }

    @Test
    void 매핑되지_않은_예외는_unknown이다() {
        // given
        RuntimeException e = new IllegalStateException("예상 밖");

        // when
        String reason = NotionImportFailureReason.of(e);

        // then
        assertThat(reason).isEqualTo("unknown");
    }
}
