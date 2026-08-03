package kr.moondeuk.api.exam.domain;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ExamNamingTest {
    @Test
    void 폴더_한개면_폴더명_모의고사() {
        assertThat(ExamNaming.generate(List.of("CS 정리"))).isEqualTo("CS 정리 모의고사");
    }

    @Test
    void 폴더_여러개면_첫폴더명_외_N개_모의고사() {
        assertThat(ExamNaming.generate(List.of("CS 정리", "OS", "네트워크")))
                .isEqualTo("CS 정리 외 2개 모의고사");
    }

    @Test
    void 폴더_두개면_외_1개_모의고사() {
        assertThat(ExamNaming.generate(List.of("CS 정리", "OS")))
                .isEqualTo("CS 정리 외 1개 모의고사");
    }
}
