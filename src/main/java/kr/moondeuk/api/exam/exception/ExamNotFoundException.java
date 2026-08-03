package kr.moondeuk.api.exam.exception;

public class ExamNotFoundException extends RuntimeException {
    public ExamNotFoundException(String examId) {
        super("모의고사를 찾을 수 없습니다: " + examId);
    }
}
