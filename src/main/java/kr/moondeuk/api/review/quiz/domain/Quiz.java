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
    String answer;
    // 객관식 보기(생성 순서 보존). 정답은 answer 텍스트와 일치하는 보기. 보기 없는 퀴즈는 빈 리스트.
    List<String> choices;
    boolean active;
    Instant createdAt;
    Instant updatedAt;

    Quiz(String id, String folderId, String question, String answer, List<String> choices,
         boolean active, Instant createdAt, Instant updatedAt) {
        this.id = id;
        this.folderId = folderId;
        this.question = question;
        this.answer = answer;
        this.choices = choices == null ? List.of() : List.copyOf(choices);
        this.active = active;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public static Quiz reconstitute(String id, String folderId, String question, String answer,
                                    List<String> choices, boolean active,
                                    Instant createdAt, Instant updatedAt) {
        return new Quiz(id, folderId, question, answer, choices, active, createdAt, updatedAt);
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

    public void editAnswer(String answer) {
        if (!Quiz.isValidAnswer(answer)){
            throw new EmptyQuizAnswerException();
        }
        this.answer = answer;
        this.updatedAt = Instant.now();
    }

    // 파생 플래그 — 폴더 활성/비활성 전파 전용(package-private). 사용자가 퀴즈 단위로 직접 제어할 수 없다.
    void changeActive(boolean active) {
        this.active = active;
        this.updatedAt = Instant.now();
    }
}
