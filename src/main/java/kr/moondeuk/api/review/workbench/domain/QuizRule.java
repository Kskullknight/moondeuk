package kr.moondeuk.api.review.workbench.domain;

import java.util.Arrays;
import java.util.stream.Collectors;

// v5 생성 프롬프트(quiz-system-v5.st 4·7장)의 규칙을 번호로 고정한 표 — 판정 프롬프트 체크리스트·코드 검사·응답 스키마·UI 배지가
// 전부 이 ID 를 쓴다. codeChecked 는 QuizRuleChecker 가 코드로도 재는 규칙(판정 호출도 같은 규칙을 본다 — 둘 다 관측).
// OVERFLOW 는 규칙 위반이 아니라 개념당 유지 수 초과 — 체크리스트에는 안 들어가고 제거 사유 배지로만 쓴다.
public enum QuizRule {

    Q1("질문은 공백·문장부호 포함 55자 이내", true),
    Q2("질문은 한국어 긍정문 단답형. \"다음 중\", \"보기 중\", \"옳은 것은\", \"고르시오\" 금지. 보기 없이 읽어도 무엇을 답할지 분명", true),
    Q3("질문에 정답을 직접 노출하지 않음", true),
    Q4("비유 속 사물, 예시 코드의 변수·함수·스레드 이름, 실행 출력 문자열, 예시의 수치 자체를 묻지 않음(그것이 설명하는 개념·원리를 물어야 함)", false),
    Q5("정답과 출제에 필요한 조건이 자료로 뒷받침됨. 외부 지식·추측으로 보충하지 않음", false),
    Q6("한 문항은 담당 개념의 학습 항목 하나만 확인함(담당 밖 내용·두 항목 섞기 금지)", false),
    A1("정답은 공백·문장부호 포함 45자 이내", true),
    A2("정답과 보기는 모두 명사 또는 명사구로 끝남. \"~는지\", \"~것\", \"~함\" 같은 절·서술형 금지", false),
    A3("보기 4개가 같은 범주(상태·주체·장소·효과·자료구조 등)이고 구체성이 비슷함", false),
    A4("보기 순서: 1번 정답, 2번 정답과 혼동되는 개념에서 같은 역할, 3번 같은 범주이지만 자료에 비춰 틀린 것, 4번 인접 학습 항목에서 같은 역할", false),
    A5("오답은 자료에 비춰 명백히 틀림. 자료상 정답이 될 수 있는 오답 없음, 각 오답이 틀린 이유를 자료로 확인 가능", false),
    A6("터무니없는 오답, 의미가 겹치는 보기, \"모두 정답\"·\"정답 없음\" 없음", true),
    A7("정답만 유독 길거나 자세해 형식으로 답이 드러나지 않음", true),
    X1("같은 묶음의 다른 문항과 같은 사실을 표현만 바꿔 반복하거나 질문·답을 뒤집어 반복하지 않음", false),
    X2("같은 묶음의 다른 문항의 질문·보기가 이 문항의 정답을 노출하지 않음", false),
    N1("부정형(\"~이 아닌 것은?\")이면 negative 가 true 이고, 자료에 3개 이상 나열된 항목에서 보기 3개 + 나열에 없는 용어 1개로 구성됨. 긍정문이면 negative 가 false", false),
    OVERFLOW("규칙은 통과했으나 개념당 유지 문항 수를 넘어 제거", true);

    private final String description;
    private final boolean codeChecked;

    QuizRule(String description, boolean codeChecked) {
        this.description = description;
        this.codeChecked = codeChecked;
    }

    public String description() {
        return description;
    }

    public boolean codeChecked() {
        return codeChecked;
    }

    // 판정 프롬프트에 넣는 체크리스트 — "ID. 설명" 한 줄씩, OVERFLOW 제외
    public static String checklist() {
        return Arrays.stream(values())
                .filter(rule -> rule != OVERFLOW)
                .map(rule -> rule.name() + ". " + rule.description)
                .collect(Collectors.joining("\n"));
    }
}
