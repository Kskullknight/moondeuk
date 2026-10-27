package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.review.generation.application.regenerate.WeakRegenerationAllocator.Allocation;
import kr.moondeuk.api.review.generation.application.regenerate.WeakRegenerationAllocator.NormalConcept;
import kr.moondeuk.api.review.generation.application.regenerate.WeakRegenerationAllocator.WeakConcept;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DEV-634 약점 재생성 배분 규칙(§F-1) — 순수 배분기 단위 테스트.
 *
 * <p>구현 클래스는 아직 없다. 테스트가 계약을 먼저 고정하며 구현은 아래 시그니처를 그대로 따른다.
 * <pre>
 * package kr.moondeuk.api.review.generation.application.regenerate;
 *
 * public final class WeakRegenerationAllocator {
 *     // againCount = 리포트 창 기준 그 개념 퀴즈들의 누적 AGAIN 수(타이브레이크용)
 *     public record WeakConcept(String conceptId, int againCount) {}
 *     // goodCount = 누적 GOOD 수. 현재 세트에 퀴즈가 없거나 이력이 없으면 0
 *     public record NormalConcept(String conceptId, int goodCount) {}
 *     // 개념별 배정 문항 수. 배정 0 인 개념은 빠져도(또는 0 으로 들어 있어도) 된다
 *     public record Allocation(Map<String, Integer> slotsByConceptId) {
 *         public int total() { ... } // 배정 합
 *     }
 *     // targetCount = N(재생성 직전 폴더의 활성·개념 있는 퀴즈 수), seed = reportId(같은 리포트면 같은 결과)
 *     public static Allocation allocate(int targetCount, List&lt;WeakConcept&gt; weak,
 *                                       List&lt;NormalConcept&gt; normal, String seed);
 * }
 * </pre>
 *
 * 규칙: 약점 슬롯 = min(2W, N), 정상 슬롯 = N − 약점 슬롯. 약점 개념당 최대 2, 정상 개념당 최대 1.
 * 2W &gt; N 이면 누적 AGAIN 이 많은 약점 개념이 2 를 받고, 정상 슬롯이 정상 개념 수보다 적으면 누적 GOOD 이 많은 개념부터 뺀다
 * (이력 없는 개념이 살아남는다). 동점은 seed 로 결정적으로 가른다.
 */
class WeakRegenerationAllocatorTest {

    static final String SEED = "report-1";

    @Test
    void 약점_개념은_2개씩_정상_개념은_1개씩_받는다() {
        Allocation allocation = WeakRegenerationAllocator.allocate(6,
                List.of(weak("w1", 1), weak("w2", 1)),
                List.of(normal("n1", 1), normal("n2", 1)), SEED);

        assertThat(slots(allocation, "w1")).isEqualTo(2);
        assertThat(slots(allocation, "w2")).isEqualTo(2);
        assertThat(slots(allocation, "n1")).isEqualTo(1);
        assertThat(slots(allocation, "n2")).isEqualTo(1);
        assertThat(allocation.total()).isEqualTo(6);
    }

    @Test
    void 약점_슬롯이_정상_슬롯보다_먼저_찬다() {
        // N=5, W=2 → 약점 4 슬롯, 정상 1 슬롯(정상 개념 3개 중 하나만)
        Allocation allocation = WeakRegenerationAllocator.allocate(5,
                List.of(weak("w1", 1), weak("w2", 1)),
                List.of(normal("n1", 1), normal("n2", 1), normal("n3", 1)), SEED);

        assertThat(slots(allocation, "w1")).isEqualTo(2);
        assertThat(slots(allocation, "w2")).isEqualTo(2);
        assertThat(slots(allocation, "n1") + slots(allocation, "n2") + slots(allocation, "n3")).isEqualTo(1);
        assertThat(allocation.total()).isEqualTo(5);
    }

    @Test
    void 새_세트_수는_N을_넘지_않는다() {
        // 정상 개념이 많아도 총량은 N=3
        Allocation allocation = WeakRegenerationAllocator.allocate(3,
                List.of(weak("w1", 2)),
                List.of(normal("n1", 0), normal("n2", 0), normal("n3", 0), normal("n4", 0), normal("n5", 0)), SEED);

        assertThat(allocation.total()).isEqualTo(3);
        assertThat(slots(allocation, "w1")).isEqualTo(2);
        assertThat(allocation.slotsByConceptId().entrySet().stream()
                .filter(e -> e.getKey().startsWith("n")).mapToInt(Map.Entry::getValue).sum()).isEqualTo(1);
    }

    @Test
    void 약점_개념당_2개_정상_개념당_1개_상한을_넘기지_않는다() {
        // N 이 넉넉해도 개념당 상한은 그대로 — 총량 미달 허용
        Allocation allocation = WeakRegenerationAllocator.allocate(20,
                List.of(weak("w1", 5), weak("w2", 1)),
                List.of(normal("n1", 3), normal("n2", 0)), SEED);

        assertThat(slots(allocation, "w1")).isEqualTo(2);
        assertThat(slots(allocation, "w2")).isEqualTo(2);
        assertThat(slots(allocation, "n1")).isEqualTo(1);
        assertThat(slots(allocation, "n2")).isEqualTo(1);
        assertThat(allocation.total()).isEqualTo(6);
    }

    @Test
    void 약점_슬롯이_모자라면_누적_AGAIN이_많은_약점_개념이_2개를_받는다() {
        // N=5, W=3 → 약점 슬롯 5: AGAIN 3·2 인 개념이 2 씩, AGAIN 1 인 개념이 1, 정상 0
        Allocation allocation = WeakRegenerationAllocator.allocate(5,
                List.of(weak("w-again1", 1), weak("w-again3", 3), weak("w-again2", 2)),
                List.of(normal("n1", 0)), SEED);

        assertThat(slots(allocation, "w-again3")).isEqualTo(2);
        assertThat(slots(allocation, "w-again2")).isEqualTo(2);
        assertThat(slots(allocation, "w-again1")).isEqualTo(1);
        assertThat(slots(allocation, "n1")).isZero();
        assertThat(allocation.total()).isEqualTo(5);
    }

    @Test
    void 약점_개념이_N보다_많으면_AGAIN_상위_개념만_받고_총량은_N이다() {
        Allocation allocation = WeakRegenerationAllocator.allocate(2,
                List.of(weak("w-low", 1), weak("w-top", 5), weak("w-mid", 3)),
                List.of(normal("n1", 0)), SEED);

        assertThat(slots(allocation, "w-top")).isEqualTo(2);
        assertThat(slots(allocation, "w-mid")).isZero();
        assertThat(slots(allocation, "w-low")).isZero();
        assertThat(slots(allocation, "n1")).isZero();
        assertThat(allocation.total()).isEqualTo(2);
    }

    @Test
    void 약점_슬롯이_W이상_2W미만이면_모든_약점_개념이_최소_1개를_받는다() {
        // N=20, W=12 → 약점 슬롯 20(≥W): 12개 모두 1개, 남는 8개는 누적 AGAIN 상위 8개념에 하나씩 → 8×2 + 4×1
        List<WeakConcept> weak = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) {
            weak.add(weak("w" + i, 100 - i)); // 동점 없음: w0 이 AGAIN 최다
        }
        java.util.Collections.reverse(weak); // 입력 순서와 무관해야 한다
        Allocation allocation = WeakRegenerationAllocator.allocate(20, weak, List.of(normal("n1", 0)), SEED);

        for (int i = 0; i < 8; i++) {
            assertThat(slots(allocation, "w" + i)).as("AGAIN 상위 w%d", i).isEqualTo(2);
        }
        for (int i = 8; i < 12; i++) {
            assertThat(slots(allocation, "w" + i)).as("AGAIN 하위 w%d", i).isEqualTo(1);
        }
        assertThat(slots(allocation, "n1")).isZero();
        assertThat(allocation.total()).isEqualTo(20);

        // 동점 섞인 변형: 2 를 받는 개념은 AGAIN 이 1 개만 받는 개념보다 작지 않다
        List<WeakConcept> tied = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) {
            tied.add(weak("t" + i, i % 3));
        }
        Allocation tiedAllocation = WeakRegenerationAllocator.allocate(20, tied, List.of(), SEED);
        assertThat(tiedAllocation.total()).isEqualTo(20);
        int minAgainOfTwos = tied.stream().filter(c -> slots(tiedAllocation, c.conceptId()) == 2)
                .mapToInt(WeakConcept::againCount).min().orElseThrow();
        int maxAgainOfOnes = tied.stream().filter(c -> slots(tiedAllocation, c.conceptId()) == 1)
                .mapToInt(WeakConcept::againCount).max().orElseThrow();
        assertThat(tied.stream().filter(c -> slots(tiedAllocation, c.conceptId()) == 2).count()).isEqualTo(8);
        assertThat(tied.stream().filter(c -> slots(tiedAllocation, c.conceptId()) == 1).count()).isEqualTo(4);
        assertThat(minAgainOfTwos).isGreaterThanOrEqualTo(maxAgainOfOnes);
    }

    @Test
    void 정상_슬롯이_모자라면_누적_GOOD이_많은_정상_개념부터_뺀다() {
        // N=4, W=1 → 정상 2 슬롯: GOOD 5 인 개념이 빠지고 GOOD 1·0 이 남는다
        Allocation allocation = WeakRegenerationAllocator.allocate(4,
                List.of(weak("w1", 1)),
                List.of(normal("n-good5", 5), normal("n-good1", 1), normal("n-good0", 0)), SEED);

        assertThat(slots(allocation, "w1")).isEqualTo(2);
        assertThat(slots(allocation, "n-good5")).isZero();
        assertThat(slots(allocation, "n-good1")).isEqualTo(1);
        assertThat(slots(allocation, "n-good0")).isEqualTo(1);
        assertThat(allocation.total()).isEqualTo(4);
    }

    @Test
    void 풀이_이력이_없는_정상_개념은_이력_있는_개념보다_먼저_살아남는다() {
        // 현재 세트에 퀴즈가 없던 개념(GOOD 0)도 정상 개념이다 — 정상 1 슬롯이면 그 개념이 받는다
        Allocation allocation = WeakRegenerationAllocator.allocate(3,
                List.of(weak("w1", 1)),
                List.of(normal("n-solved", 2), normal("n-unseen", 0)), SEED);

        assertThat(slots(allocation, "n-unseen")).isEqualTo(1);
        assertThat(slots(allocation, "n-solved")).isZero();
        assertThat(allocation.total()).isEqualTo(3);
    }

    @Test
    void 같은_seed면_동점_타이브레이크가_결정적이다() {
        List<WeakConcept> weak = List.of(weak("w1", 1), weak("w2", 1), weak("w3", 1));
        List<NormalConcept> normal = List.of(normal("n1", 1), normal("n2", 1), normal("n3", 1));

        // N=4: 약점 4 슬롯을 3개 개념이 나누고(동점), 정상 0 — 같은 seed 는 같은 답
        Allocation first = WeakRegenerationAllocator.allocate(4, weak, normal, SEED);
        Allocation second = WeakRegenerationAllocator.allocate(4, weak, normal, SEED);
        assertThat(first.slotsByConceptId()).isEqualTo(second.slotsByConceptId());
        assertThat(first.total()).isEqualTo(4);

        // 정상 동점(N=3 → 약점 2 + 정상 1 슬롯을 3개 개념이 겨룸)도 같은 seed 면 같은 개념이 받는다
        Allocation third = WeakRegenerationAllocator.allocate(3, List.of(weak("w1", 1)), normal, SEED);
        Allocation fourth = WeakRegenerationAllocator.allocate(3, List.of(weak("w1", 1)), normal, SEED);
        assertThat(third.slotsByConceptId()).isEqualTo(fourth.slotsByConceptId());
        assertThat(third.total()).isEqualTo(3);
    }

    @Test
    void N이_0이면_아무것도_배분하지_않는다() {
        Allocation allocation = WeakRegenerationAllocator.allocate(0,
                List.of(weak("w1", 1)), List.of(normal("n1", 0)), SEED);

        assertThat(allocation.total()).isZero();
    }

    @Test
    void 어떤_입력에도_개념당_상한과_총량_상한이_지켜진다() {
        for (int n = 0; n <= 12; n++) {
            for (int w = 1; w <= 4; w++) {
                for (int m = 0; m <= 5; m++) {
                    List<WeakConcept> weak = new java.util.ArrayList<>();
                    for (int i = 0; i < w; i++) {
                        weak.add(weak("w" + i, i % 3));
                    }
                    List<NormalConcept> normal = new java.util.ArrayList<>();
                    for (int i = 0; i < m; i++) {
                        normal.add(normal("n" + i, i % 2));
                    }
                    Allocation allocation = WeakRegenerationAllocator.allocate(n, weak, normal, SEED);

                    int weakSlots = Math.min(2 * w, n);
                    int expectedWeak = Math.min(weakSlots, 2 * w);
                    int expectedNormal = Math.min(n - weakSlots, m);
                    assertThat(allocation.total())
                            .as("N=%d W=%d M=%d 총량", n, w, m)
                            .isLessThanOrEqualTo(n)
                            .isEqualTo(expectedWeak + expectedNormal);
                    for (WeakConcept concept : weak) {
                        assertThat(slots(allocation, concept.conceptId())).isBetween(0, 2);
                    }
                    for (NormalConcept concept : normal) {
                        assertThat(slots(allocation, concept.conceptId())).isBetween(0, 1);
                    }
                    int weakTotal = weak.stream().mapToInt(c -> slots(allocation, c.conceptId())).sum();
                    assertThat(weakTotal).as("N=%d W=%d M=%d 약점 합", n, w, m).isEqualTo(expectedWeak);
                }
            }
        }
    }

    // --- 헬퍼 ---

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
