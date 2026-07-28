package kr.moondeuk.api.shared.exception;

import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRequiredException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.ConnectionSyncInProgressException;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.connection.exception.NotionPageNotFoundException;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.content.exception.EmptyNotionPageException;
import kr.moondeuk.api.content.exception.EmptyUploadedFileException;
import kr.moondeuk.api.content.exception.FileNotUploadedException;
import kr.moondeuk.api.content.exception.UnsupportedFileTypeException;
import kr.moondeuk.api.member.exception.InvalidIdTokenException;
import kr.moondeuk.api.member.exception.MemberNotFoundException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizAnswerException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizChoicesException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizQuestionException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.generation.exception.QuizGenerationJobNotFoundException;
import kr.moondeuk.api.review.quiz.exception.QuizNotFoundException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardAccessDeniedException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardAlreadyReviewedException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardNotActiveException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardNotFoundException;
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

    @ExceptionHandler({IllegalArgumentException.class, EmptyQuizQuestionException.class,
            EmptyQuizAnswerException.class, EmptyQuizChoicesException.class,
            UnsupportedFileTypeException.class, FileNotUploadedException.class,
            EmptyNotionPageException.class, EmptyUploadedFileException.class})
    public ProblemDetail handleBadRequest(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler({ConnectionAccessDeniedException.class, QuizFolderAccessDeniedException.class,
            ContentAccessDeniedException.class, ReviewCardAccessDeniedException.class})
    public ProblemDetail handleForbidden(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
    }

    @ExceptionHandler({ConnectionNotFoundException.class, NotionPageNotFoundException.class,
            QuizGenerationJobNotFoundException.class, QuizFolderNotFoundException.class,
            QuizNotFoundException.class, ContentNotFoundException.class,
            ReviewCardNotFoundException.class, MemberNotFoundException.class})
    public ProblemDetail handleNotFound(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler({ConnectionSyncInProgressException.class, ConnectionRevokedException.class,
            ConnectionRequiredException.class, ReviewCardNotActiveException.class,
            ReviewCardAlreadyReviewedException.class})
    public ProblemDetail handleConflict(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(NotionApiException.class)
    public ProblemDetail handleBadGateway(NotionApiException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
    }
}
