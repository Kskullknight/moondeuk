package kr.moondeuk.api.review.generation.application.regenerate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * DEV-634 약점 재생성 슬롯 배분기(§F-1).
 *
 * <p>순수 정적 계산이다. 약점 슬롯 = min(2W, N), 정상 슬롯 = N − 약점 슬롯.
 * 약점 개념은 개념당 최대 2 — 약점 슬롯 ≥ W 면 모두 1개 + 남는 슬롯을 누적 AGAIN 많은 순으로 하나씩,
 * 약점 슬롯 < W 면 누적 AGAIN 많은 순으로 2개씩. 정상 개념은 누적 GOOD 이 적은 순으로 개념당 최대 1 을 받는다.
 * 동점은 seed 로 셔플한 순서를 따르므로 같은 seed(리포트)면 같은 결과가 나온다.
 */
public final class WeakRegenerationAllocator {

    private static final int WEAK_PER_CONCEPT = 2;
    private static final int NORMAL_PER_CONCEPT = 1;

    private WeakRegenerationAllocator() {
    }

    /** againCount = 리포트 창 기준 그 개념 퀴즈들의 누적 AGAIN 수(타이브레이크용). */
    public record WeakConcept(String conceptId, int againCount) {
    }

    /** goodCount = 누적 GOOD 수. 현재 세트에 퀴즈가 없거나 이력이 없으면 0. */
    public record NormalConcept(String conceptId, int goodCount) {
    }

    /** 개념별 배정 문항 수. 배정이 0 인 개념은 포함되지 않는다. */
    public record Allocation(Map<String, Integer> slotsByConceptId) {

        public Allocation {
            slotsByConceptId = Collections.unmodifiableMap(new LinkedHashMap<>(slotsByConceptId));
        }

        /** 배정 합. */
        public int total() {
            return slotsByConceptId.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    /**
     * @param targetCount N — 재생성 직전 폴더의 활성·개념 있는 퀴즈 수
     * @param seed        reportId — 같은 리포트면 같은 결과
     */
    public static Allocation allocate(int targetCount, List<WeakConcept> weak,
                                      List<NormalConcept> normal, String seed) {
        Map<String, Integer> slots = new LinkedHashMap<>();
        if (targetCount <= 0) {
            return new Allocation(slots);
        }

        int weakSlots = Math.min(WEAK_PER_CONCEPT * weak.size(), targetCount);
        int normalSlots = targetCount - weakSlots;

        List<WeakConcept> weakOrder = new ArrayList<>(weak);
        Collections.shuffle(weakOrder, new Random(seed.hashCode()));
        weakOrder.sort(Comparator.comparingInt(WeakConcept::againCount).reversed());
        if (weakSlots >= weakOrder.size()) {
            // W ≤ 약점 슬롯: 모든 약점 개념에 1개씩, 남는 슬롯은 누적 AGAIN 많은 개념부터 하나씩 더 (§4.2)
            int extras = weakSlots - weakOrder.size();
            for (int i = 0; i < weakOrder.size(); i++) {
                slots.put(weakOrder.get(i).conceptId(), i < extras ? WEAK_PER_CONCEPT : 1);
            }
        } else {
            // 약점 슬롯 < W: 모두에게 1개도 못 준다 — AGAIN 상위 개념부터 2개씩
            int remaining = weakSlots;
            for (WeakConcept concept : weakOrder) {
                if (remaining <= 0) {
                    break;
                }
                int given = Math.min(WEAK_PER_CONCEPT, remaining);
                slots.put(concept.conceptId(), given);
                remaining -= given;
            }
        }

        List<NormalConcept> normalOrder = new ArrayList<>(normal);
        Collections.shuffle(normalOrder, new Random(seed.hashCode()));
        normalOrder.sort(Comparator.comparingInt(NormalConcept::goodCount));
        for (int i = 0; i < normalOrder.size() && i < normalSlots; i++) {
            slots.put(normalOrder.get(i).conceptId(), NORMAL_PER_CONCEPT);
        }

        return new Allocation(slots);
    }
}
