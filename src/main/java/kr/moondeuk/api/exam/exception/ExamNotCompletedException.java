package kr.moondeuk.api.exam.exception;

public class ExamNotCompletedException extends RuntimeException {
    public ExamNotCompletedException(String examId) {
        super("아직 완료되지 않은 모의고사입니다: " + examId);
    }
}
