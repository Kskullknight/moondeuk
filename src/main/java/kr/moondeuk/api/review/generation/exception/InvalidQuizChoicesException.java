package kr.moondeuk.api.review.generation.exception;

// 생성된 퀴즈에 유효한 객관식 보기가 없을 때(누락·정답 불일치·중복 등) 발생. 잡을 실패 처리한다(재시도 대상).
public class InvalidQuizChoicesException extends RuntimeException {
    public InvalidQuizChoicesException() {
        super("생성된 퀴즈의 객관식 보기가 유효하지 않습니다.");
    }
}
