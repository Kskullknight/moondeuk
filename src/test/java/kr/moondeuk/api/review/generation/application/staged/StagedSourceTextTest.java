package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.support.FakeS3ContentReader;

// 형식별 원문(DEV-694 큐 경로) — 파일 준비 워커는 전사할 형식인지 보고, md·txt 는 원문을 바로 창 하나로 둔다.
class StagedSourceTextTest {

    private final FakeS3ContentReader reader = new FakeS3ContentReader();
    private final StagedSourceText sourceText = new StagedSourceText(mock(TranscribeStage.class), reader);

    private static Content content(FileType type, String url) {
        return Content.create("c1", "m", "자료." + type.name().toLowerCase(), type, 10L, url);
    }

    @Nested
    class 전사_여부 {

        @Test
        void md_txt_는_전사하지_않고_나머지는_전사한다() {
            assertThat(sourceText.transcribes(content(FileType.MD, "u"))).isFalse();
            assertThat(sourceText.transcribes(content(FileType.TXT, "u"))).isFalse();
            assertThat(sourceText.transcribes(content(FileType.PDF, "u"))).isTrue();
            assertThat(sourceText.transcribes(content(FileType.DOCX, "u"))).isTrue();
            assertThat(sourceText.transcribes(content(FileType.PPTX, "u"))).isTrue();
        }
    }

    @Nested
    class 원문_읽기 {

        @Test
        void md_는_UTF_8_로_읽는다() {
            // given
            reader.register("s3://md", "# 세포\n\n세포는 기본 단위다.".getBytes(StandardCharsets.UTF_8));

            // when
            String text = sourceText.readPlain(content(FileType.MD, "s3://md"));

            // then
            assertThat(text).isEqualTo("# 세포\n\n세포는 기본 단위다.");
        }

        @Test
        void txt_는_인코딩을_판별해_읽는다() {
            // given — 한글 txt 는 EUC-KR 로 올라오기도 한다
            reader.register("s3://txt", "핵은 유전 물질을 담는다.".getBytes(java.nio.charset.Charset.forName("EUC-KR")));

            // when
            String text = sourceText.readPlain(content(FileType.TXT, "s3://txt"));

            // then
            assertThat(text).isEqualTo("핵은 유전 물질을 담는다.");
        }
    }
}
