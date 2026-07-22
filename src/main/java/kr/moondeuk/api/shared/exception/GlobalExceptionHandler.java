package kr.moondeuk.api.shared.exception;

import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRequiredException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.ConnectionSyncInProgressException;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.connection.exception.NotionPageNotFoundException;
import kr.moondeuk.api.content.exception.ContentAccessDeniedException;
import kr.moondeuk.api.content.exception.ContentNotFoundException;
import kr.moondeuk.api.content.exception.FileNotUploadedException;
import kr.moondeuk.api.content.exception.UnsupportedFileTypeException;
import kr.moondeuk.api.member.exception.InvalidIdTokenException;
import kr.moondeuk.api.review.exception.QuizGenerationJobNotFoundException;
import kr.moondeuk.api.review.exception.ReviewCardAccessDeniedException;
import kr.moondeuk.api.review.exception.ReviewCardNotActiveException;
import kr.moondeuk.api.review.exception.ReviewCardNotFoundException;
import kr.moondeuk.api.member.exception.InvalidRefreshTokenException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler({InvalidIdTokenException.class, InvalidRefreshTokenException.class})
    public ProblemDetail handleUnauthorized(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, e.getMessage());
    }

    @ExceptionHandler({IllegalArgumentException.class, UnsupportedFileTypeException.class,
            FileNotUploadedException.class})
    public ProblemDetail handleBadRequest(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler({ConnectionAccessDeniedException.class, ContentAccessDeniedException.class,
            ReviewCardAccessDeniedException.class})
    public ProblemDetail handleForbidden(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
    }

    @ExceptionHandler({ConnectionNotFoundException.class, NotionPageNotFoundException.class,
            QuizGenerationJobNotFoundException.class, ContentNotFoundException.class,
            ReviewCardNotFoundException.class})
    public ProblemDetail handleNotFound(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler({ConnectionSyncInProgressException.class, ConnectionRevokedException.class,
            ConnectionRequiredException.class, ReviewCardNotActiveException.class})
    public ProblemDetail handleConflict(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(NotionApiException.class)
    public ProblemDetail handleBadGateway(NotionApiException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
    }
}
