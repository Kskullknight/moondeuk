package kr.moondeuk.api.review.workbench.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.domain.Violation.Source;

// 코드로 잴 수 있는 v5 규칙(QuizRule.codeChecked) — 비용 0 이라 판정 호출과 별개로 모든 문항에 돌린다.
// 정규화(ConceptPlan.normalizeAnswer 와 같은 규칙: 소문자·공백·괄호·구두점 제거)로 표기 차이를 무시한다.
// 코드 위반은 fail-open 이 없는 확정 제거라 보수적으로 잰다(리뷰 10/14: 운영 실행 3,075문항 재현에서 보기 포함 검사가 7% 를
// 합성어 형제("커널 스레드"·"스레드")로 오탐) — 의미 겹침·합성어 판단은 판정 호출(A6·Q3 판정)에 맡긴다.
public final class QuizRuleChecker {

    static final int MAX_QUESTION_CHARS = 55;
    static final int MAX_CHOICE_CHARS = 20; // 정답·보기 공통 상한(공백·문장부호 포함)
    // Q3: 정규화 후 2자 이하 정답("커널"·"상태")은 다른 용어 안에 우연히 들어가므로 안 잰다
    static final int MIN_ANSWER_CHARS_FOR_LEAK = 3;
    // A7: 정답이 유일 최장이고 다음으로 긴 보기의 1.5배 이상이며 차이가 6자 이상일 때
    static final double LONGEST_RATIO = 1.5;
    static final int LONGEST_MIN_GAP = 6;

    private static final List<String> CHOICE_DEPENDENT_PHRASES = List.of("다음 중", "보기 중", "옳은 것은", "고르시오", "고르세요");
    private static final List<String> ALL_OR_NONE_PHRASES = List.of("모두 정답", "정답 없음", "모두 옳", "위의 모두", "모두 해당", "해당 없음");

    private QuizRuleChecker() {
    }

    public static List<Violation> check(QuizCommand quiz) {
        List<Violation> violations = new ArrayList<>();
        String question = quiz.question() == null ? "" : quiz.question().strip();
        String answer = quiz.answer() == null ? "" : quiz.answer().strip();

        if (question.length() > MAX_QUESTION_CHARS) {
            violations.add(code(QuizRule.Q1, "질문 " + question.length() + "자"));
        }
        CHOICE_DEPENDENT_PHRASES.stream().filter(question::contains).findFirst()
                .ifPresent(phrase -> violations.add(code(QuizRule.Q2, "\"" + phrase + "\" 포함")));
        String normalizedAnswer = ConceptPlan.normalizeAnswer(answer);
        if (normalizedAnswer.length() >= MIN_ANSWER_CHARS_FOR_LEAK && leaksAnswer(question, answer)) {
            violations.add(code(QuizRule.Q3, "질문에 정답 \"" + answer + "\" 포함"));
        }
        if (answer.length() > MAX_CHOICE_CHARS) {
            violations.add(code(QuizRule.A1, "정답 " + answer.length() + "자"));
        } else {
            quiz.choices().stream().filter(choice -> choice != null && choice.strip().length() > MAX_CHOICE_CHARS)
                    .findFirst().ifPresent(choice -> violations.add(code(QuizRule.A1,
                            "보기 \"" + choice + "\" " + choice.strip().length() + "자")));
        }
        allOrNone(quiz.choices()).ifPresent(choice -> violations.add(code(QuizRule.A6, "보기 \"" + choice + "\"")));
        duplicated(quiz.choices()).ifPresent(reason -> violations.add(code(QuizRule.A6, reason)));
        if (answerUniquelyLongest(answer, quiz.choices())) {
            violations.add(code(QuizRule.A7, "정답 " + normalizedAnswer.length() + "자(괄호 제외), 나머지 최장 "
                    + longestOther(answer, quiz.choices()) + "자"));
        }
        return List.copyOf(violations);
    }

    // 정답 원문이 질문에 그대로 들어 있고 그 앞이 단어 경계(문장 시작·공백·괄호·구두점)일 때만 노출로 본다.
    // "멀티스레드" 안의 "스레드"(앞이 한글)는 다른 용어. 뒤쪽은 조사("준비 큐에서")가 붙을 수 있어 경계를 요구하지 않는다.
    static boolean leaksAnswer(String question, String answer) {
        int from = 0;
        while (true) {
            int at = question.indexOf(answer, from);
            if (at < 0) {
                return false;
            }
            if (at == 0 || !Character.isLetterOrDigit(question.charAt(at - 1))) {
                return true;
            }
            from = at + 1;
        }
    }

    private static java.util.Optional<String> allOrNone(List<String> choices) {
        for (String choice : choices) {
            String lower = choice == null ? "" : choice.toLowerCase(Locale.ROOT);
            if (ALL_OR_NONE_PHRASES.stream().anyMatch(lower::contains)) {
                return java.util.Optional.of(choice);
            }
        }
        return java.util.Optional.empty();
    }

    // 정규화 후 같은 보기(표기만 다른 중복). 포함 관계("커널 스레드" ⊃ "스레드")는 혼동 쌍일 수 있어 코드로 재지 않는다
    private static java.util.Optional<String> duplicated(List<String> choices) {
        List<String> normalized = choices.stream().map(ConceptPlan::normalizeAnswer).toList();
        for (int i = 0; i < normalized.size(); i++) {
            for (int j = i + 1; j < normalized.size(); j++) {
                if (!normalized.get(i).isEmpty() && normalized.get(i).equals(normalized.get(j))) {
                    return java.util.Optional.of("보기 \"" + choices.get(i) + "\" 와 \"" + choices.get(j) + "\" 가 같음");
                }
            }
        }
        return java.util.Optional.empty();
    }

    // 길이는 정규화 후(원어 병기 괄호·공백 제외)로 잰다 — "프로세스 제어 블록(PCB)" 가 병기 때문에 길어 보이지 않게
    private static boolean answerUniquelyLongest(String answer, List<String> choices) {
        int longestOther = longestOther(answer, choices);
        if (longestOther < 0) {
            return false;
        }
        int answerLength = ConceptPlan.normalizeAnswer(answer).length();
        int gap = answerLength - longestOther;
        return gap >= LONGEST_MIN_GAP && answerLength >= longestOther * LONGEST_RATIO;
    }

    // 정답이 아닌 보기 중 정규화 길이가 가장 긴 것 — 오답이 없으면 -1
    private static int longestOther(String answer, List<String> choices) {
        return choices.stream().filter(choice -> choice != null && !choice.strip().equals(answer))
                .mapToInt(choice -> ConceptPlan.normalizeAnswer(choice).length()).max().orElse(-1);
    }

    private static Violation code(QuizRule rule, String reason) {
        return new Violation(rule, Source.CODE, reason);
    }
}
