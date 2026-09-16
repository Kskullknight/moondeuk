package kr.moondeuk.api.review.workbench.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

class ProvenanceTest {

    @Test
    void 연속_구간_출처는_chunks가_null이고_중간점은_구간_가운데다() {
        Provenance provenance = new Provenance(2, 5);
        assertThat(provenance.chunks()).isNull();
        assertThat(provenance.midpoint()).isEqualTo(3.0);
        assertThat(provenance).isEqualTo(new Provenance(2, 5, null));
    }

    @Test
    void 흩어진_출처는_정렬_중복제거된_인덱스와_min_max_구간을_가진다() {
        Provenance provenance = Provenance.scattered(List.of(7, 2, 7, 4));
        assertThat(provenance.chunks()).containsExactly(2, 4, 7);
        assertThat(provenance.chunkStart()).isEqualTo(2);
        assertThat(provenance.chunkEnd()).isEqualTo(8);
    }

    @Test
    void 흩어진_출처의_중간점은_멤버_인덱스의_중앙값이다() {
        // 홀수: 가운데 값. 짝수: 가운데 둘의 평균
        assertThat(Provenance.scattered(List.of(0, 5, 9)).midpoint()).isEqualTo(5.0);
        assertThat(Provenance.scattered(List.of(0, 1, 8, 9)).midpoint()).isEqualTo(4.5);
    }

    @Test
    void 빈_목록이나_음수_인덱스는_예외다() {
        assertThatThrownBy(() -> Provenance.scattered(List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Provenance.scattered(List.of(-1, 2))).isInstanceOf(IllegalArgumentException.class);
    }
}
