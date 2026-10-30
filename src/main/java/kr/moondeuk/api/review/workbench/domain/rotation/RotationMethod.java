package kr.moondeuk.api.review.workbench.domain.rotation;

import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

// 회전 판정 방식 — 정답 계산(기하)은 여기 한곳에 둔다. 각도는 모두 시계방향, 0·90·180·270.
//  - ABSOLUTE: 원본을 시계 applied 만큼 돌린 이미지 1장 → 정방향으로 만드는 데 필요한 시계 보정각 (base − applied) mod 360
//  - COMPARE: 이미지 4장(A~D). 정답 칸이 t 인 시험에서 칸 j 는 원본을 (base + 90·(j − t)) 돌린 것 → 칸 t 만 정방향
// base 는 파일 단위 "원본 보정각"(렌더한 원본을 시계 base 만큼 돌리면 정방향).
public enum RotationMethod {
    ABSOLUTE, COMPARE;

    public static final String UNREADABLE = "unreadable";
    public static final List<Integer> ANGLES = List.of(0, 90, 180, 270);
    public static final List<String> LABELS = List.of("A", "B", "C", "D");
    // 방식마다 페이지당 시험 수 — 절대 판정은 돌린 각도 4가지, 비교는 정답 칸 위치 4가지
    public static final int VARIANTS = 4;

    public List<String> choiceValues() {
        List<String> answers = this == ABSOLUTE ? ANGLES.stream().map(String::valueOf).toList() : LABELS;
        return Stream.concat(answers.stream(), Stream.of(UNREADABLE)).toList();
    }

    // ABSOLUTE 시험 variant 의 원본 회전각
    public static int appliedRotation(int variant) {
        return ANGLES.get(variant);
    }

    public static String absoluteExpected(int baseRotation, int appliedRotation) {
        return String.valueOf(Math.floorMod(baseRotation - appliedRotation, 360));
    }

    // COMPARE 시험 variant(정답 칸 t)의 칸별 원본 회전각
    public static List<Integer> cellRotations(int baseRotation, int correctCell) {
        return IntStream.range(0, LABELS.size())
                .mapToObj(j -> Math.floorMod(baseRotation + 90 * (j - correctCell), 360))
                .toList();
    }

    public static String compareExpected(int correctCell) {
        return LABELS.get(correctCell);
    }
}
