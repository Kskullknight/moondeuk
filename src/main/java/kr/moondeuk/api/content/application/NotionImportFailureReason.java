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

// 노션 업로드 실패 예외 → PostHog notion_import_failed의 reason 문자열.
// 문자열은 택소노미 문서(Notion)와 API 응답 code에 맞춰져 있으므로 바꾸면 양쪽을 같이 고친다.
final class NotionImportFailureReason {

    private NotionImportFailureReason() {
    }

    static String of(RuntimeException e) {
        if (e instanceof ConnectionRevokedException) return "connection_revoked";
        if (e instanceof NotionUnauthorizedException) return "unauthorized";
        if (e instanceof NotionPageIncompleteException) return "notion_page_incomplete";
        // API 응답 reason(download_failed/upload_failed/timeout)과 동일 문자열을 쓴다
        if (e instanceof NotionImageRelocationException relocation) return relocation.getReason();
        if (e instanceof NotionApiException) return "notion_api_error";
        if (e instanceof ConnectionNotFoundException) return "connection_not_found";
        if (e instanceof NotionPageNotFoundException) return "page_not_found";
        if (e instanceof ConnectionAccessDeniedException) return "access_denied";
        if (e instanceof NotionPageSizeLimitExceededException) return "notion_page_size_exceeded";
        // API 응답 code(NOTION_PAGE_EMPTY / STORAGE_FAILED)와 같은 사실을 같은 이름으로 (DEV-471)
        if (e instanceof EmptyNotionPageException) return "notion_page_empty";
        if (e instanceof S3UploadException) return "storage_failed";
        // 가져오기 때 토큰 측정(DEV-645) — API 응답 code(TOKEN_COUNT_FAILED / SOURCE_PARSE_FAILED)와 같은 이름
        if (e instanceof TokenCountException) return "token_count_failed";
        if (e instanceof SourceParseException) return "source_parse_failed";
        return "unknown";
    }
}
