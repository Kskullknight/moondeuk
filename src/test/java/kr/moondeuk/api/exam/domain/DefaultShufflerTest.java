package kr.moondeuk.api.exam.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultShufflerTest {

    private final DefaultShuffler shuffler = new DefaultShuffler();

    @Test
    void 원소를_잃거나_더하지_않는다() {
        List<String> items = List.of("1", "2", "3", "4", "5");
        assertThat(shuffler.shuffle(items)).containsExactlyInAnyOrderElementsOf(items);
    }

    @Test
    void 원본_리스트를_변경하지_않는다() {
        List<String> items = List.of("1", "2", "3"); // 불변 리스트 — 변경 시도 시 예외
        List<String> result = shuffler.shuffle(items);
        assertThat(items).containsExactly("1", "2", "3");
        assertThat(result).isNotSameAs(items);
    }

    @Test
    void 빈_리스트와_단일_원소도_처리한다() {
        assertThat(shuffler.shuffle(List.of())).isEmpty();
        assertThat(shuffler.shuffle(List.of("1"))).containsExactly("1");
    }
}
