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

    private final FileSplitterFactory factory = new FileSplitterFactory(reader, 300, 3000, 100, 6000);

    @Nested
    class 스플리터_생성 {

        @Test
        void MD는_섹션_상한_분할을_병합_앞에_조립한다() {
            // given — 본문 100자 섹션. 상한 60이면 헤더 절단 뒤 상한 분할이 먼저 돌아 두 조각이 되고,
            // 각 조각은 min(1) 이상이라 병합되지 않는다
            S3ContentReader longReader = url -> ("# 제목\n" + "가".repeat(50) + "\n\n" + "나".repeat(50))
                    .getBytes(StandardCharsets.UTF_8);
            FileSplitterFactory capped = new FileSplitterFactory(longReader, 1, 60, 0, 60);
            Content content = Content.create("content-1", "member-1", "문서.md", FileType.MD, 10L, "s3://bucket/doc.md");

            // when
            List<Chunk> chunks = capped.create(FileType.MD).splitFile(content);

            // then
            assertThat(chunks).extracting(Chunk::getText)
                    .containsExactly("# 제목\n" + "가".repeat(50), "# 제목\n" + "나".repeat(50));
        }

        @Test
        void MD는_헤더_절단_후_계층_병합까지_조립한다() {
            // given — 두 섹션 모두 min(300자) 미만이라 병합 전략이 조립되었다면 하나로 합쳐진다
            Content content = Content.create("content-1", "member-1", "문서.md", FileType.MD, 10L, "s3://bucket/doc.md");

            // when
            List<Chunk> chunks = factory.create(FileType.MD).splitFile(content);

            // then
            assertThat(chunks).extracting(Chunk::getText)
                    .containsExactly("# 제목\n본문\n\n## 소제목\n둘째 본문");
        }

        @Test
        void MD는_min_max_오버라이드로_병합_기준을_바꿔_조립한다() {
            // given — minChars=1이면 모든 섹션이 min 이상이라 병합되지 않는다
            Content content = Content.create("content-1", "member-1", "문서.md", FileType.MD, 10L, "s3://bucket/doc.md");

            // when — force도 min(1) 이하여야 하므로 0(비활성)을 함께 지정한다
            List<Chunk> chunks = factory.create(FileType.MD, 1, 3000, 0).splitFile(content);

            // then
            assertThat(chunks).extracting(Chunk::getText)
                    .containsExactly("# 제목\n본문", "## 소제목\n둘째 본문");
        }

        @Test
        void 오버라이드가_null이면_기본값으로_조립한다() {
            // given
            Content content = Content.create("content-1", "member-1", "문서.md", FileType.MD, 10L, "s3://bucket/doc.md");

            // when
            List<Chunk> chunks = factory.create(FileType.MD, null, null, null).splitFile(content);

            // then — 설정값(min=300, max=3000) 기준으로 병합된다
            assertThat(chunks).extracting(Chunk::getText)
                    .containsExactly("# 제목\n본문\n\n## 소제목\n둘째 본문");
        }

        @Test
        void PDF는_전용_프리뷰_경로를_쓰므로_생성_시점에_거부한다() {
            // when & then — PDF 분할은 pdf-split-preview(PdfSplitPreviewService) 경로가 담당한다(DEV-423)
            assertThatThrownBy(() -> factory.create(FileType.PDF))
                    .isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        void TXT는_평문_스플리터를_만든다() {
            assertThat(factory.create(FileType.TXT)).isInstanceOf(PlainTextSplitter.class);
        }

        @Test
        void DOC_DOCX는_아직_분할하지_않는다() {
            assertThatThrownBy(() -> factory.create(FileType.DOCX)).isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> factory.create(FileType.DOC)).isInstanceOf(UnsupportedOperationException.class);
        }
    }
}
