package kr.moondeuk.api.review.generation.infrastructure.ai.splitter;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.MarkdownHeaderHierarchyMergeStrategy;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.MarkdownHeaderSplitStrategy;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.MarkdownSectionCapStrategy;

class PlainTextSplitterTest {

    private static final String URL = "https://bucket.s3.us-east-1.amazonaws.com/member/m/notes.txt";

    private static PlainTextSplitter splitter(byte[] bytes) {
        return new PlainTextSplitter(url -> bytes, new MarkdownHeaderHierarchyMergeStrategy(
                new MarkdownSectionCapStrategy(new MarkdownHeaderSplitStrategy(), 40), 10, 40, 5));
    }

    private static Content txt() {
        return Content.create("c1", "m", "notes.txt", FileType.TXT, 1L, URL);
    }

    @Test
    void 헤더_없는_평문은_섹션_상한으로_잘려_여러_청크가_된다() {
        String text = "첫 문단 첫 줄입니다.\n\n둘째 문단입니다 조금 더 깁니다.\n\n셋째 문단도 있습니다 마지막.";

        List<Chunk> chunks = splitter(text.getBytes(StandardCharsets.UTF_8)).splitFile(txt());

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(String.join("", chunks.stream().map(Chunk::getText).toList()).replace("\n", ""))
                .isEqualTo(text.replace("\n", ""));
    }

    @Test
    void UTF8_BOM은_제거된다() {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] body = "본문".getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, bytes, 0, bom.length);
        System.arraycopy(body, 0, bytes, bom.length, body.length);

        List<Chunk> chunks = splitter(bytes).splitFile(txt());

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).getText()).isEqualTo("본문");
    }

    @Test
    void UTF8이_아니면_CP949로_읽는다() {
        byte[] bytes = "한글 메모".getBytes(Charset.forName("MS949"));

        List<Chunk> chunks = splitter(bytes).splitFile(txt());

        assertThat(chunks.get(0).getText()).isEqualTo("한글 메모");
    }
}
