package kr.moondeuk.api.review.generation.infrastructure.ai.splitter;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileSplitterFactoryTest {

    private final S3ContentReader reader =
            url -> "# 제목\n본문\n## 소제목\n둘째 본문".getBytes(StandardCharsets.UTF_8);

    private final FileSplitterFactory factory = new FileSplitterFactory(reader);

    @Nested
    class 스플리터_생성 {

        @Test
        void MD는_헤더_기준으로_자르는_스플리터를_조립한다() {
            // given
            Content content = Content.create("content-1", "member-1", "문서.md", FileType.MD, 10L, "s3://bucket/doc.md");

            // when
            List<Chunk> chunks = factory.create(FileType.MD).splitFile(content);

            // then
            assertThat(chunks).extracting(Chunk::getText)
                    .containsExactly("# 제목\n본문", "## 소제목\n둘째 본문");
        }

        @Test
        void PDF_스플리터는_아직_분할을_지원하지_않는다() {
            // given
            Content content = Content.create("content-2", "member-1", "문서.pdf", FileType.PDF, 10L, "s3://bucket/doc.pdf");

            // when & then
            assertThatThrownBy(() -> factory.create(FileType.PDF).splitFile(content))
                    .isInstanceOf(UnsupportedOperationException.class);
        }
    }
}
