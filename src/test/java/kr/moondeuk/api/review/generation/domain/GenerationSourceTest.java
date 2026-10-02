package kr.moondeuk.api.review.generation.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GenerationSourceTest {

    @Test
    void 널이나_빈값은_FILE로_판정한다() {
        assertThat(GenerationSource.fromNullable(null)).isEqualTo(GenerationSource.FILE);
        assertThat(GenerationSource.fromNullable("")).isEqualTo(GenerationSource.FILE);
        assertThat(GenerationSource.fromNullable("   ")).isEqualTo(GenerationSource.FILE);
    }

    @Test
    void image_값은_대소문자_공백_무관하게_IMAGE로_판정한다() {
        assertThat(GenerationSource.fromNullable("image")).isEqualTo(GenerationSource.IMAGE);
        assertThat(GenerationSource.fromNullable("IMAGE")).isEqualTo(GenerationSource.IMAGE);
        assertThat(GenerationSource.fromNullable("  Image  ")).isEqualTo(GenerationSource.IMAGE);
    }

    @Test
    void 알수없는_값은_FILE로_폴백한다() {
        // 임의 문자열·서버가 판정하는 notion 이 계측에 그대로 새지 않게 한다.
        assertThat(GenerationSource.fromNullable("notion")).isEqualTo(GenerationSource.FILE);
        assertThat(GenerationSource.fromNullable("camera")).isEqualTo(GenerationSource.FILE);
        assertThat(GenerationSource.fromNullable("garbage")).isEqualTo(GenerationSource.FILE);
    }

    @Test
    void analyticsValue는_소문자다() {
        assertThat(GenerationSource.FILE.analyticsValue()).isEqualTo("file");
        assertThat(GenerationSource.IMAGE.analyticsValue()).isEqualTo("image");
    }
}
