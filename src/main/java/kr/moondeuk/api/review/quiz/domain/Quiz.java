package kr.moondeuk.api.review.quiz.domain;

import kr.moondeuk.api.review.quiz.exception.EmptyQuizAnswerException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizQuestionException;
import lombok.Getter;

import java.time.Instant;
import java.util.List;

@Getter
public class Quiz {

    String id;
    String folderId;
    String question;
    // 객관식 보기(생성 순서 보존).
    List<String> choices;
    // 정답 보기 번호(choices 의 0-based 인덱스). 정답 텍스트는 choices.get(answerNumber) 로 해석.
    int answerNumber;
    boolean active;
    Instant createdAt;
    Instant updatedAt;

    Quiz(String id, String folderId, String question, List<String> choices, int answerNumber,
         boolean active, Instant createdAt, Instant updatedAt) {
        this.id = id;
        this.folderId = folderId;
        this.question = question;
        this.choices = List.copyOf(choices);
        this.answerNumber = answerNumber;
        this.active = active;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public static Quiz reconstitute(String id, String folderId, String question, List<String> choices,
                                    int answerNumber, boolean active,
                                    Instant createdAt, Instant updatedAt) {
        return new Quiz(id, folderId, question, choices, answerNumber, active, createdAt, updatedAt);
    }

    // 정답 텍스트 — 보기 번호로 해석. 조회 응답은 지금처럼 이 값을 텍스트로 내려준다.
    public String getAnswer() {
        if (answerNumber < 0 || answerNumber >= choices.size()) {
            return null;
        }
        return choices.get(answerNumber);
    }

    public static boolean isValidQuestion (String question) {
        return question != null && !question.isBlank();
    }

    public static boolean isValidAnswer (String answer) {
        return answer != null && !answer.isBlank();
    }

    public void editQuestion(String question) {
        if (!Quiz.isValidQuestion(question)){
            throw new EmptyQuizQuestionException();
        }
        this.question = question;
        this.updatedAt = Instant.now();
    }

    // 정답 수정 — 새 정답은 기존 보기 중 하나여야 한다(보기 텍스트 → 번호로 환산).
    public void editAnswer(String answer) {
        if (!Quiz.isValidAnswer(answer)){
            throw new EmptyQuizAnswerException();
        }
        int index = choices.indexOf(answer);
        if (index < 0) {
            throw new EmptyQuizAnswerException();
        }
        this.answerNumber = index;
        this.updatedAt = Instant.now();
    }

    // 파생 플래그 — 폴더 활성/비활성 전파 전용(package-private). 사용자가 퀴즈 단위로 직접 제어할 수 없다.
    void changeActive(boolean active) {
        this.active = active;
        this.updatedAt = Instant.now();
    }
}
