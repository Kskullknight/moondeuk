package kr.moondeuk.api.review.quiz.domain;

import kr.moondeuk.api.review.quiz.exception.EmptyQuizChoicesException;

import java.util.List;

// 출처(source*)는 생성 파이프라인이 파일 루프에서 태깅한다(DEV-373) — LLM 응답 파싱 시점엔 없어 null 허용.
public record QuizCommand(String question, String answer, List<String> choices,
                          String sourceFileId, String sourceName, SourceType sourceType) {

    // choices 가 null 이면 조용히 빈 리스트로 만들지 않고 오류로 처리한다(비어 있음은 생성 시점 검증에서 거부).
    public QuizCommand {
        if (choices == null) {
            throw new EmptyQuizChoicesException();
        }
        choices = List.copyOf(choices);
    }

    public QuizCommand(String question, String answer, List<String> choices) {
        this(question, answer, choices, null, null, null);
    }

    // 보기 없는 생성 호환용(빈 리스트). 빈 보기는 addQuiz/생성 검증에서 거부된다.
    public QuizCommand(String question, String answer) {
        this(question, answer, List.of());
    }

    // 이 커맨드를 만든 원본 소스를 태깅한 사본 — 퀴즈별 출처 저장(DEV-373)용.
    public QuizCommand withSource(String sourceFileId, String sourceName, SourceType sourceType) {
        return new QuizCommand(question, answer, choices, sourceFileId, sourceName, sourceType);
    }

    public boolean isValid() {
        return question != null && !question.isBlank()
                && answer != null && !answer.isBlank();
    }

    // 객관식 보기 품질 검증: 보기가 2개 이상, 공백 없음, 서로 중복 없음, 정답(answer)이 보기 중 정확히 1개.
    public boolean hasValidChoices() {
        if (choices.size() < 2) {
            return false;
        }
        if (choices.stream().anyMatch(choice -> choice == null || choice.isBlank())) {
            return false;
        }
        if (choices.stream().distinct().count() != choices.size()) {
            return false;
        }
        return choices.stream().filter(choice -> choice.equals(answer)).count() == 1;
    }
}
