package kr.moondeuk.api.review.generation.infrastructure.ai.splitter;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.MarkdownHeaderSplitStrategy;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MarkdownSplitterTest {

    private static Content content(String url) {
        return Content.create("content-1", "member-1", "문서.md", FileType.MD, 10L, url);
    }

    private static S3ContentReader readerReturning(Map<String, String> markdownByUrl) {
        return url -> markdownByUrl.get(url).getBytes(StandardCharsets.UTF_8);
    }

    @Nested
    class 파일_분할 {

        @Test
        void 콘텐츠_url의_마크다운을_내려받아_헤더_기준으로_자른다() {
            // given
            String markdown = "# 트랜잭션\n원자성을 보장한다.\n## 격리 수준\n더티 리드.";
            S3ContentReader reader = readerReturning(Map.of("s3://bucket/doc.md", markdown));
            MarkdownSplitter splitter = new MarkdownSplitter(reader, new MarkdownHeaderSplitStrategy());

            // when
            List<Chunk> chunks = splitter.splitFile(content("s3://bucket/doc.md"));

            // then
            assertThat(chunks).extracting(Chunk::getText)
                    .containsExactly("# 트랜잭션\n원자성을 보장한다.", "## 격리 수준\n더티 리드.");
        }

        @Test
        void 바이트를_UTF8로_해석한다() {
            // given
            String markdown = "# 한글 제목\n본문 내용";
            S3ContentReader reader = readerReturning(Map.of("s3://bucket/kr.md", markdown));
            MarkdownSplitter splitter = new MarkdownSplitter(reader, new MarkdownHeaderSplitStrategy());

            // when
            List<Chunk> chunks = splitter.splitFile(content("s3://bucket/kr.md"));

            // then
            assertThat(chunks).extracting(Chunk::getText).containsExactly("# 한글 제목\n본문 내용");
        }
    }
}
