package kr.moondeuk.api.review.quiz.domain;

import kr.moondeuk.api.review.quiz.exception.EmptyQuizAnswerException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizQuestionException;
import lombok.Getter;

import java.time.Instant;
import java.util.ArrayList;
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
    // 이 퀴즈를 만든 원본 소스(DEV-373). 생성 시점 스냅샷 — 소스가 지워져도 표시가 유지된다.
    // 저장 도입(V18) 전 퀴즈는 셋 다 null 일 수 있다(복수 소스 폴더는 소급 불가).
    String sourceFileId;
    String sourceName;
    SourceType sourceType;
    // 리포트 메타(DEV-626·628, V18·V19): 어느 주제·개념에서 나왔고 근거 문장·쪽수가 무엇인지. 단계 파이프라인 외 경로와
    // 도입 전 퀴즈는 null. evidencePages 는 오름차순 쪽수 — 빈 목록은 단계 경로지만 쪽 정보가 없는 자료(md·txt).
    String topicId;
    String conceptId;
    String evidenceSentence;
    List<Integer> evidencePages;
    Instant createdAt;
    Instant updatedAt;

    Quiz(String id, String folderId, String question, List<String> choices, int answerNumber,
         boolean active, String sourceFileId, String sourceName, SourceType sourceType,
         String topicId, String conceptId, String evidenceSentence, List<Integer> evidencePages,
         Instant createdAt, Instant updatedAt) {
        this.id = id;
        this.folderId = folderId;
        this.question = question;
        this.choices = List.copyOf(choices);
        this.answerNumber = answerNumber;
        this.active = active;
        this.sourceFileId = sourceFileId;
        this.sourceName = sourceName;
        this.sourceType = sourceType;
        this.topicId = topicId;
        this.conceptId = conceptId;
        this.evidenceSentence = evidenceSentence;
        this.evidencePages = evidencePages == null ? null : List.copyOf(evidencePages);
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public static Quiz reconstitute(String id, String folderId, String question, List<String> choices,
                                    int answerNumber, boolean active,
                                    String sourceFileId, String sourceName, SourceType sourceType,
                                    String topicId, String conceptId, String evidenceSentence,
                                    List<Integer> evidencePages, Instant createdAt, Instant updatedAt) {
        return new Quiz(id, folderId, question, choices, answerNumber, active,
                sourceFileId, sourceName, sourceType, topicId, conceptId, evidenceSentence, evidencePages,
                createdAt, updatedAt);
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

    // 정답 수정 (DEV-340) — 기존 보기 텍스트면 정답 재지정, 새 텍스트면 정답 보기의 내용을 교체한다.
    // 앱의 정답 편집 UI 는 자유 텍스트라(보기 편집 화면 없음) 새 텍스트 거부는 곧 정답 수정 불가였다.
    // 내용 교체 시 번호를 유지해 보기 중복이 생기지 않는다.
    public void editAnswer(String answer) {
        if (!Quiz.isValidAnswer(answer)){
            throw new EmptyQuizAnswerException();
        }
        int index = choices.indexOf(answer);
        if (index >= 0) {
            this.answerNumber = index;
        } else {
            List<String> updated = new ArrayList<>(choices);
            updated.set(answerNumber, answer);
            this.choices = List.copyOf(updated);
        }
        this.updatedAt = Instant.now();
    }

    // 파생 플래그 — 폴더 활성/비활성 전파 전용(package-private). 사용자가 퀴즈 단위로 직접 제어할 수 없다.
    void changeActive(boolean active) {
        this.active = active;
        this.updatedAt = Instant.now();
    }
}
