package kr.moondeuk.api.exam.controller;

import kr.moondeuk.api.exam.exception.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// TODO: 전역 GlobalExceptionHandler 도착 시 이 advice 흡수.
@RestControllerAdvice(assignableTypes = ExamController.class)
public class ExamExceptionHandler {

    @ExceptionHandler(ExamNotFoundException.class)
    ProblemDetail notFound(ExamNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler({EmptyExamCreationException.class, InvalidChoiceException.class})
    ProblemDetail badRequest(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler({ExamAlreadyCompletedException.class, ExamNotCompletedException.class, QuestionAlreadyAnsweredException.class})
    ProblemDetail conflict(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(ExamQuestionNotFoundException.class)
    ProblemDetail questionNotFound(ExamQuestionNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }
}
