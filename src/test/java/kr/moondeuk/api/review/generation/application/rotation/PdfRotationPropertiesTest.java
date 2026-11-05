package kr.moondeuk.api.review.generation.application.rotation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PdfRotationPropertiesTest {

    @Test
    void 표본_쪽수가_1_미만이면_기동에_실패한다() {
        assertThatThrownBy(() -> new PdfRotationProperties(true, 0.7, null, null, null, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sample-pages");
    }

    @Test
    void 표본_쪽수를_비우면_기본값_5를_쓴다() {
        assertThat(new PdfRotationProperties(true, 0.7, null, null, null, null).samplePages()).isEqualTo(5);
    }
}
