package kr.moondeuk.api.review.quiz.domain;

import kr.moondeuk.api.review.quiz.exception.EmptyQuizChoicesException;

import java.util.List;

// 출처(source*)는 생성 파이프라인이 파일 루프에서 태깅한다(DEV-373) — LLM 응답 파싱 시점엔 없어 null 허용.
// 리포트 메타(topicId·conceptId·evidenceSentence·evidencePages, DEV-626·628)는 단계 파이프라인이 채운다 — 그 외 경로는 null.
// evidencePages 는 근거가 있는 쪽수(오름차순). null = 메타 없음, 빈 목록 = 단계 경로지만 쪽 정보가 없는 자료(md·txt).
public record QuizCommand(String question, String answer, List<String> choices,
                          String sourceFileId, String sourceName, SourceType sourceType,
                          String topicId, String conceptId, String evidenceSentence, List<Integer> evidencePages) {

    public QuizCommand {
        if (choices == null) {
            throw new EmptyQuizChoicesException();
        }
        choices = List.copyOf(choices);
        evidencePages = evidencePages == null ? null : List.copyOf(evidencePages);
    }

    public QuizCommand(String question, String answer, List<String> choices,
                       String sourceFileId, String sourceName, SourceType sourceType) {
        this(question, answer, choices, sourceFileId, sourceName, sourceType, null, null, null, null);
    }

    public QuizCommand(String question, String answer, List<String> choices) {
        this(question, answer, choices, null, null, null);
    }

    // 보기 없는 생성 호환용(빈 리스트). 빈 보기는 addQuiz/생성 검증에서 거부된다.
    public QuizCommand(String question, String answer) {
        this(question, answer, List.of());
    }

    // 이 커맨드를 만든 원본 소스를 태깅한 사본 — 퀴즈별 출처 저장(DEV-373)용. 리포트 메타는 그대로 가져간다.
    public QuizCommand withSource(String sourceFileId, String sourceName, SourceType sourceType) {
        return new QuizCommand(question, answer, choices, sourceFileId, sourceName, sourceType,
                topicId, conceptId, evidenceSentence, evidencePages);
    }

    // 어느 주제·개념에서 나왔고 근거 문장·쪽수가 무엇인지 태깅한 사본(DEV-626·628). conceptId 는 범위 밖이면 null.
    public QuizCommand withReportMeta(String topicId, String conceptId, String evidenceSentence,
                                      List<Integer> evidencePages) {
        return new QuizCommand(question, answer, choices, sourceFileId, sourceName, sourceType,
                topicId, conceptId, evidenceSentence, evidencePages);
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
