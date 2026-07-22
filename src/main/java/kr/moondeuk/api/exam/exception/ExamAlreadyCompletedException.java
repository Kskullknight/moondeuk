package kr.moondeuk.api.exam.exception;

public class ExamAlreadyCompletedException extends RuntimeException {
    public ExamAlreadyCompletedException(String examId) {
        super("이미 완료된 모의고사입니다: " + examId);
    }
}
