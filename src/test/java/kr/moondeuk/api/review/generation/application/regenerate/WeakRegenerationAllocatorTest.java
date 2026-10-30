package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.review.generation.application.regenerate.WeakRegenerationAllocator.Allocation;
import kr.moondeuk.api.review.generation.application.regenerate.WeakRegenerationAllocator.NormalConcept;
import kr.moondeuk.api.review.generation.application.regenerate.WeakRegenerationAllocator.WeakConcept;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DEV-634 약점 재생성 배분 규칙(§F-1 개정, 2026-10-27) — 순수 배분기 단위 테스트.
 *
 * <p>총량 상한이 없다: 약점 개념은 개념당 2, 정상 개념은 개념당 1 을 항상 받는다(합 = 2W + 정상 개념 수).
 * 예전 규칙(약점 슬롯 = min(2W, N), 정상 슬롯 = N − 약점 슬롯)은 세트 크기를 지키느라 정상 개념 일부가 매번
 * 문항을 잃어 재생성할수록 개념 커버리지가 줄었다(75 → 74 → 73).
 */
class WeakRegenerationAllocatorTest {

    @Test
    void 약점_개념은_2개씩_정상_개념은_1개씩_받는다() {
        Allocation allocation = WeakRegenerationAllocator.allocate(
                List.of(weak("w1", 1), weak("w2", 3)),
                List.of(normal("n1", 1), normal("n2", 0)));

        assertThat(slots(allocation, "w1")).isEqualTo(2);
        assertThat(slots(allocation, "w2")).isEqualTo(2);
        assertThat(slots(allocation, "n1")).isEqualTo(1);
        assertThat(slots(allocation, "n2")).isEqualTo(1);
        assertThat(allocation.total()).isEqualTo(6);
    }

    @Test
    void 약점이_많아도_정상_개념은_하나도_빠지지_않는다() {
        List<WeakConcept> weak = IntStream.rangeClosed(1, 10).mapToObj(i -> weak("w" + i, i)).toList();
        List<NormalConcept> normal = List.of(normal("n1", 5), normal("n2", 0), normal("n3", 2));

        Allocation allocation = WeakRegenerationAllocator.allocate(weak, normal);

        weak.forEach(w -> assertThat(slots(allocation, w.conceptId())).as(w.conceptId()).isEqualTo(2));
        normal.forEach(n -> assertThat(slots(allocation, n.conceptId())).as(n.conceptId()).isEqualTo(1));
        assertThat(allocation.total()).isEqualTo(23);
    }

    @Test
    void 약점_개념이_없으면_정상_개념만_1개씩_받는다() {
        Allocation allocation = WeakRegenerationAllocator.allocate(List.of(),
                List.of(normal("n1", 0), normal("n2", 0)));

        assertThat(slots(allocation, "n1")).isEqualTo(1);
        assertThat(slots(allocation, "n2")).isEqualTo(1);
        assertThat(allocation.total()).isEqualTo(2);
    }

    @Test
    void 개념이_하나도_없으면_빈_배분이다() {
        Allocation allocation = WeakRegenerationAllocator.allocate(List.of(), List.of());

        assertThat(allocation.slotsByConceptId()).isEmpty();
        assertThat(allocation.total()).isZero();
    }

    @Test
    void 배정_0인_개념은_없다() {
        Allocation allocation = WeakRegenerationAllocator.allocate(
                List.of(weak("w1", 0)), List.of(normal("n1", 9), normal("n2", 9)));

        assertThat(allocation.slotsByConceptId().values()).allSatisfy(slot -> assertThat(slot).isPositive());
        assertThat(allocation.slotsByConceptId()).hasSize(3);
    }

    static WeakConcept weak(String conceptId, int againCount) {
        return new WeakConcept(conceptId, againCount);
    }

    static NormalConcept normal(String conceptId, int goodCount) {
        return new NormalConcept(conceptId, goodCount);
    }

    static int slots(Allocation allocation, String conceptId) {
        return allocation.slotsByConceptId().getOrDefault(conceptId, 0);
    }
}
