package kr.moondeuk.api.exam.exception;

public class EmptyExamCreationException extends RuntimeException {
    public EmptyExamCreationException() {
        super("활성 퀴즈가 없어 모의고사를 생성할 수 없습니다.");
    }
}
