package kr.moondeuk.api.review.workbench.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class RunSlotTest {

    @Test
    void 파이프라인이_한_번이면_id가_키이고_여러_번이면_번호가_붙는다() {
        List<RunSlot> keyed = RunSlot.assignKeys(List.of(
                new RunSlot(null, "cluster", Map.of("kMethod", "concepts")),
                new RunSlot(null, "baseline", Map.of()),
                new RunSlot(null, "cluster", Map.of("kMethod", "leiden"))));

        assertThat(keyed).extracting(RunSlot::key).containsExactly("cluster#1", "baseline", "cluster#2");
        assertThat(keyed.get(2).options()).containsEntry("kMethod", "leiden");
    }

    @Test
    void 옛_형식은_id마다_옵션_있는_슬롯_하나다() {
        List<RunSlot> slots = RunSlot.fromPipelines(List.of("semantic", "refine"),
                Map.of("semantic", Map.of("targetChars", 5000)));

        assertThat(slots).extracting(RunSlot::key).containsExactly("semantic", "refine");
        assertThat(slots.get(0).options()).containsEntry("targetChars", 5000);
        assertThat(slots.get(1).options()).isEmpty();
    }

    @Test
    void 파이프라인이_비면_예외다() {
        assertThatThrownBy(() -> new RunSlot("k", " ", Map.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
