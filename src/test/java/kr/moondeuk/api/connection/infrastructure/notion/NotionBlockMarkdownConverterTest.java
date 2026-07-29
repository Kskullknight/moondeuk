package kr.moondeuk.api.connection.infrastructure.notion;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NotionBlockMarkdownConverterTest {

    ObjectMapper objectMapper = new ObjectMapper();
    NotionBlockMarkdownConverter converter = new NotionBlockMarkdownConverter();

    BlockNode block(String type, String text) {
        return block(type, text, List.of());
    }

    BlockNode block(String type, String text, List<BlockNode> children) {
        try {
            JsonNode json = objectMapper.readTree("""
                    {
                      "type": "%s",
                      "%s": {
                        "rich_text": [{"plain_text": "%s"}]
                      }
                    }
                    """.formatted(type, type, text));
            return new BlockNode(json, children);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Nested
    class 기본_블록_변환 {

        @Test
        void 문단은_그대로_텍스트가_된다() {
            // when
            String markdown = converter.toMarkdown(List.of(block("paragraph", "안녕하세요")));

            // then
            assertThat(markdown).isEqualTo("안녕하세요");
        }

        @Test
        void 헤딩은_레벨에_맞는_샵_기호가_붙는다() {
            // when
            String markdown = converter.toMarkdown(List.of(
                    block("heading_1", "제목1"),
                    block("heading_2", "제목2"),
                    block("heading_3", "제목3")));

            // then
            assertThat(markdown).isEqualTo("# 제목1\n\n## 제목2\n\n### 제목3");
        }

        @Test
        void 리스트와_할일과_인용은_마크다운_기호가_붙는다() {
            // when
            String markdown = converter.toMarkdown(List.of(
                    block("bulleted_list_item", "항목"),
                    block("numbered_list_item", "순번 항목"),
                    block("to_do", "할 일"),
                    block("quote", "인용문")));

            // then
            assertThat(markdown).isEqualTo("- 항목\n\n1. 순번 항목\n\n- [ ] 할 일\n\n> 인용문");
        }

        @Test
        void 코드_블록은_언어와_함께_펜스로_감싼다() throws Exception {
            // given
            JsonNode json = objectMapper.readTree("""
                    {
                      "type": "code",
                      "code": {
                        "rich_text": [{"plain_text": "int a = 1;"}],
                        "language": "java"
                      }
                    }
                    """);

            // when
            String markdown = converter.toMarkdown(List.of(new BlockNode(json, List.of())));

            // then
            assertThat(markdown).isEqualTo("```java\nint a = 1;\n```");
        }

        @Test
        void 구분선은_수평선이_된다() throws Exception {
            // given
            JsonNode json = objectMapper.readTree("""
                    {"type": "divider", "divider": {}}
                    """);

            // when
            String markdown = converter.toMarkdown(List.of(new BlockNode(json, List.of())));

            // then
            assertThat(markdown).isEqualTo("---");
        }
    }

    @Nested
    class 중첩_블록_변환 {

        @Test
        void 토글의_자식은_들여쓰기로_이어진다() {
            // when
            String markdown = converter.toMarkdown(List.of(
                    block("toggle", "토글 제목", List.of(block("paragraph", "숨은 내용")))));

            // then
            assertThat(markdown).isEqualTo("토글 제목\n\n  숨은 내용");
        }

        @Test
        void 콜아웃도_인용처럼_변환된다() {
            // when
            String markdown = converter.toMarkdown(List.of(block("callout", "주의하세요")));

            // then
            assertThat(markdown).isEqualTo("> 주의하세요");
        }
    }

    @Nested
    class 미지원_타입_폴백 {

        @Test
        void 미지원_타입이라도_rich_text가_있으면_평문으로_뽑는다() {
            // when
            String markdown = converter.toMarkdown(List.of(block("unknown_fancy_block", "그래도 텍스트")));

            // then
            assertThat(markdown).isEqualTo("그래도 텍스트");
        }

        @Test
        void 개명된_meeting_notes_타입도_폴백으로_본문을_남긴다() {
            // given - 노션 2026-03-11에서 transcription 블록이 meeting_notes로 개명됐다.
            // 타입명이 바뀌어도 rich_text 폴백이 유지되는지까지만 본다.
            // 실제 AI 미팅 노트는 본문이 자식 블록에 있을 수 있어, 그 보존 여부는 실 워크스페이스 확인 대상이다.

            // when
            String markdown = converter.toMarkdown(List.of(block("meeting_notes", "회의 본문")));

            // then
            assertThat(markdown).isEqualTo("회의 본문");
        }

        @Test
        void rich_text가_없는_미지원_타입은_건너뛴다() throws Exception {
            // given
            JsonNode json = objectMapper.readTree("""
                    {"type": "image", "image": {"external": {"url": "https://example.com/a.png"}}}
                    """);

            // when
            String markdown = converter.toMarkdown(List.of(
                    new BlockNode(json, List.of()), block("paragraph", "본문")));

            // then
            assertThat(markdown).isEqualTo("본문");
        }
    }
}
