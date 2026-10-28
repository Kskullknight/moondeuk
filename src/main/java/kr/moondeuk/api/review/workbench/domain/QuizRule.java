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
    Q4("비유 속 사물, 예시를 위해 지어낸 변수·스레드 이름, 실행 출력 문자열, 예시의 수치 자체를 묻지 않음. 표준 함수·시스템 콜·API 이름과 그 의미(fork·exec·pthread_create·exit 값 등)는 학습 내용이라 위반이 아님", false),
    Q5("정답과 출제에 필요한 조건이 자료로 뒷받침됨. 외부 지식·추측으로 보충하지 않음", false),
    Q6("문항이 담당 개념과 무관한 내용을 물음. 담당 개념의 한 측면을 묻거나 다른 개념의 사실을 조건으로 함께 쓰는 것은 위반이 아님", false),
    A1("정답과 보기 4개 모두 공백·문장부호 포함 20자 이내", true),
    A2("정답·보기가 \"~는지\", \"~인지\", \"~것\" 이나 \"~다\" 로 끝나는 절·문장임. \"~음\"·\"~함\" 같은 명사형 종결은 위반이 아님", false),
    A3("보기 4개가 같은 종류(모두 인물·모두 기구·모두 사건 등)라 형식만으로 정답이 드러나지 않음. 같은 종류 안의 세부 범주 차이는 위반이 아님", false),
    A4("오답 3개가 학습에 의미 있는 항목(혼동되기 쉬운 개념·같은 종류의 틀린 항목·인접 학습 항목 등)임. 보기 순서는 보지 않음", false),
    A5("질문의 조건에서 정답이 될 수 있는 오답이 없음(자료상 정답으로도 읽히거나 정답과 같은 뜻인 보기). 자료에 등장하지 않는 오답은 그 자체로는 위반이 아님", false),
    A6("의미가 같은 보기가 두 개 이상이거나 \"모두 정답\"·\"정답 없음\" 이 있음. 그럴듯하지 않은 오답은 위반이 아님", true),
    A7("정답만 유독 길거나 자세해 형식으로 답이 드러나지 않음", true),
    X1("같은 묶음의 다른 문항과 정답·근거 문장이 같아 사실상 같은 문제임(뒤 번호 문항에만 적음). 같은 주제의 다른 측면·반대 조건을 묻는 것은 위반이 아님", false),
    X2("같은 묶음의 다른 문항의 질문 문장이 이 문항의 질문과 정답을 함께 진술해, 그 문항만 읽어도 이 문항이 풀림(뒤 번호 문항에만 적음). 다른 문항의 보기에 이 정답이 나오는 것, 공통 용어가 들어간 것은 위반이 아님", false),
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
