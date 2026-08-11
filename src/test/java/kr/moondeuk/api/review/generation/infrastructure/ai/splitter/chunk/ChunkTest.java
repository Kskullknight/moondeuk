package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChunkTest {

    @Nested
    class 생성 {

        @Test
        void of로_생성하면_text를_보관한다() {
            // given
            String text = "## 2.1 격리 수준\n더티 리드가 발생한다.";

            // when
            Chunk chunk = Chunk.of(text);

            // then
            assertThat(chunk.getText()).isEqualTo(text);
        }
    }
}
