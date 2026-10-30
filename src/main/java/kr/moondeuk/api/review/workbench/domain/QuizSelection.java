package kr.moondeuk.api.review.workbench.domain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import kr.moondeuk.api.review.workbench.domain.Violation.Source;

// 과생성 문항의 제거 결정(순수 함수) — 위반이 하나라도 있으면 제거(사용자 결정 10/14), 남은 것 중 개념당 keepPerConcept 를 넘는
// 분량은 생성 순서대로 뒤쪽을 OVERFLOW 로 제거. 개념이 연결되지 않은 문항(conceptIndex null)은 초과를 재지 않는다 — 연결 오류는
// 1순위 관측 지표라 그대로 남겨 본다. 결정은 입력 순서·인덱스를 보존한다(UI·meta 가 같은 인덱스를 쓴다).
public final class QuizSelection {

    // conceptIndex: 정상 연결된 개념 번호(연결 오류면 null), violations: 코드 검사 + 판정이 모은 위반
    public record Item(Integer conceptIndex, List<Violation> violations) {
        public Item {
            violations = List.copyOf(violations);
        }
    }

    // index: 입력 위치, removed: 제거 여부, overflow: 제거 사유가 초과인지, violations: 제거 사유(초과면 OVERFLOW 하나)
    public record Decision(int index, boolean removed, boolean overflow, List<Violation> violations) {
        public Decision {
            violations = List.copyOf(violations);
        }
    }

    private QuizSelection() {
    }

    public static List<Decision> select(List<Item> items, int keepPerConcept) {
        if (keepPerConcept < 1) {
            throw new IllegalArgumentException("개념당 유지 수는 1 이상: " + keepPerConcept);
        }
        List<Decision> decisions = new ArrayList<>();
        Map<Integer, Integer> keptByConcept = new HashMap<>();
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            if (!item.violations().isEmpty()) {
                decisions.add(new Decision(i, true, false, item.violations()));
                continue;
            }
            if (item.conceptIndex() != null) {
                int kept = keptByConcept.merge(item.conceptIndex(), 1, Integer::sum);
                if (kept > keepPerConcept) {
                    decisions.add(new Decision(i, true, true, List.of(new Violation(QuizRule.OVERFLOW, Source.CODE,
                            "개념 " + item.conceptIndex() + " 의 " + kept + "번째 (유지 " + keepPerConcept + ")"))));
                    continue;
                }
            }
            decisions.add(new Decision(i, false, false, List.of()));
        }
        return List.copyOf(decisions);
    }
}
