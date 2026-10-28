package kr.moondeuk.api.review.generation.application.regenerate;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DEV-634 약점 재생성 슬롯 배분기(§F-1, 2026-10-27 개정).
 *
 * <p>순수 정적 계산이다. 약점 개념은 개념당 2, 정상 개념은 개념당 1 을 항상 받는다 — 총량 상한이 없다(합 = 2W + 정상 개념 수).
 * 예전 규칙(약점 슬롯 = min(2W, N), 정상 슬롯 = N − 약점 슬롯)은 세트 크기 N 을 지키느라 약점이 생길 때마다
 * 정상 개념 일부가 문항을 잃어 재생성을 반복할수록 개념 커버리지가 줄었다(75 → 74 → 73). 세트는 약점만큼 커진다.
 * againCount/goodCount 는 더 이상 배분량을 바꾸지 않지만 호출 측 집계·로그가 쓰므로 레코드에 남긴다.
 */
public final class WeakRegenerationAllocator {

    static final int WEAK_PER_CONCEPT = 2;
    static final int NORMAL_PER_CONCEPT = 1;

    private WeakRegenerationAllocator() {
    }

    /** againCount = 리포트 창 기준 그 개념 퀴즈들의 누적 AGAIN 수. */
    public record WeakConcept(String conceptId, int againCount) {
    }

    /** goodCount = 누적 GOOD 수. 현재 세트에 퀴즈가 없거나 이력이 없으면 0. */
    public record NormalConcept(String conceptId, int goodCount) {
    }

    /** 개념별 배정 문항 수. 모든 개념이 양수 배정을 받는다(약점 순 → 정상 순). */
    public record Allocation(Map<String, Integer> slotsByConceptId) {
        public Allocation {
            slotsByConceptId = Collections.unmodifiableMap(new LinkedHashMap<>(slotsByConceptId));
        }

        /** 배정 합. */
        public int total() {
            return slotsByConceptId.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    public static Allocation allocate(List<WeakConcept> weak, List<NormalConcept> normal) {
        Map<String, Integer> slots = new LinkedHashMap<>();
        for (WeakConcept concept : weak) {
            slots.put(concept.conceptId(), WEAK_PER_CONCEPT);
        }
        for (NormalConcept concept : normal) {
            slots.putIfAbsent(concept.conceptId(), NORMAL_PER_CONCEPT);
        }
        return new Allocation(slots);
    }
}
