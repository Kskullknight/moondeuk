package kr.moondeuk.api.content.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ContentTest {

    @Nested
    class 생성 {

        @Test
        void create하면_id와_생성시각이_채워지고_필드가_보존된다() {
            // when
            Content content = Content.create("content-1", "member-1", "note.md", FileType.MD, 42L, "https://s3/note.md");

            // then
            assertThat(content.getId()).isNotBlank();
            assertThat(content.getMemberId()).isEqualTo("member-1");
            assertThat(content.getName()).isEqualTo("note.md");
            assertThat(content.getFileType()).isEqualTo(FileType.MD);
            assertThat(content.getFileSize()).isEqualTo(42L);
            assertThat(content.getUrl()).isEqualTo("https://s3/note.md");
            assertThat(content.getCreatedAt()).isNotNull();
        }

        @Test
        void create하면_이름의_경로_문자가_정제되어_저장된다() {
            // when
            Content content = Content.create("content-1", "member-1", "a/b\\c#note.md", FileType.MD, 42L, "https://s3/note.md");

            // then
            assertThat(content.getName()).isEqualTo("a_b_c_note.md");
        }

        @Test
        void create하면_자모_분리형_NFD_이름이_완성형_NFC로_정규화되어_저장된다() {
            // given — macOS 파일명은 자모가 분리된 NFD("류성" = 5코드포인트)로 올라온다
            String nfdName = "\u1105\u1172\u1109\u1165\u11BC.pdf";

            // when
            Content content = Content.create("content-1", "member-1", nfdName, FileType.PDF, 42L, "https://s3/x.pdf");

            // then — 완성형 "류성"(2코드포인트)으로 저장된다
            assertThat(content.getName()).isEqualTo("\uB958\uC131.pdf");
        }
    }

    @Nested
    class 노션_콘텐츠 {

        @Test
        void createFromNotion하면_제목의_경로_문자가_정제되지_않고_그대로_저장된다() {
            // when
            Content content = Content.createFromNotion("content-1", "member-1", "CS/네트워크", FileType.MD,
                    42L, "https://s3/page.md", "notion-page-1");

            // then
            assertThat(content.getName()).isEqualTo("CS/네트워크");
        }

        @Test
        void createFromNotion하면_NFD_제목이_NFC로_정규화되되_경로_문자는_그대로_보존된다() {
            // given
            String nfdTitle = "CS/\u1105\u1172\u1109\u1165\u11BC";

            // when
            Content content = Content.createFromNotion("content-1", "member-1", nfdTitle, FileType.MD,
                    42L, "https://s3/page.md", "notion-page-1");

            // then
            assertThat(content.getName()).isEqualTo("CS/\uB958\uC131");
        }

        @Test
        void createFromNotion하면_notionPageId가_보존된다() {
            // when
            Content content = Content.createFromNotion("content-1", "member-1", "페이지", FileType.MD,
                    42L, "https://s3/page.md", "notion-page-1");

            // then
            assertThat(content.getNotionPageId()).isEqualTo("notion-page-1");
            assertThat(content.getMemberId()).isEqualTo("member-1");
            assertThat(content.getName()).isEqualTo("페이지");
        }

        @Test
        void 노션_유래_콘텐츠면_isFromNotion이_참이다() {
            // given
            Content notion = Content.createFromNotion("content-1", "member-1", "페이지", FileType.MD,
                    42L, "https://s3/page.md", "notion-page-1");
            Content file = Content.create("content-2", "member-1", "note.pdf", FileType.PDF, 1L, "https://s3/note.pdf");

            // when & then
            assertThat(notion.isFromNotion()).isTrue();
            assertThat(file.isFromNotion()).isFalse();
        }

        @Test
        void refreshContent하면_fileSize와_url만_갱신되고_name_notionPageId_createdAt은_유지된다() {
            // given
            Content content = Content.createFromNotion("content-1", "member-1", "페이지", FileType.MD,
                    42L, "https://s3/page.md", "notion-page-1");
            var createdAt = content.getCreatedAt();

            // when
            content.refreshContent(99L, "https://s3/page-v2.md");

            // then
            assertThat(content.getFileSize()).isEqualTo(99L);
            assertThat(content.getUrl()).isEqualTo("https://s3/page-v2.md");
            assertThat(content.getName()).isEqualTo("페이지");
            assertThat(content.getNotionPageId()).isEqualTo("notion-page-1");
            assertThat(content.getCreatedAt()).isEqualTo(createdAt);
        }
    }

    @Nested
    class LLM_입력_토큰_수 {

        @Test
        void 새로_만든_콘텐츠는_LLM_입력_토큰_수가_없다() {
            // when
            Content content = Content.create("content-1", "member-1", "note.pdf", FileType.PDF, 1L, "https://s3/note.pdf");

            // then
            assertThat(content.getLlmInputTokens()).isNull();
        }

        @Test
        void reconstitute하면_LLM_입력_토큰_수가_보존된다() {
            // when
            Content content = Content.reconstitute("content-1", "member-1", "note.pdf", FileType.PDF, 1L,
                    "https://s3/note.pdf", Instant.now(), null, 13_000);

            // then
            assertThat(content.getLlmInputTokens()).isEqualTo(13_000);
        }

        @Test
        void refreshContent하면_LLM_입력_토큰_수가_비워진다() {
            // given
            Content content = Content.reconstitute("content-1", "member-1", "페이지", FileType.MD, 42L,
                    "https://s3/page.md", Instant.now(), "notion-page-1", 13_000);

            // when
            content.refreshContent(99L, "https://s3/page.md");

            // then
            assertThat(content.getLlmInputTokens()).isNull();
        }
    }

    @Nested
    class 소유권_판정 {

        @Test
        void 만든_회원이면_소유자다() {
            // given
            Content content = Content.create("content-1", "member-1", "note.md", FileType.MD, 1L, "https://s3/note.md");

            // when & then
            assertThat(content.isOwnedBy("member-1")).isTrue();
            assertThat(content.isOwnedBy("member-2")).isFalse();
        }
    }

    @Nested
    class 키_생성 {

        @Test
        void 같은_입력이면_같은_key를_재생성한다() {
            // when
            String key1 = Content.generateKey("m1", FileSource.FILE, "c1-note", FileType.PDF);
            String key2 = Content.generateKey("m1", FileSource.FILE, "c1-note", FileType.PDF);

            // then
            assertThat(key1).isEqualTo(key2);
        }

        @Test
        void key는_회원_디렉터리_이름_확장자_경로로_구성된다() {
            // when
            String fileKey = Content.generateKey("m1", FileSource.FILE, "c1-note", FileType.PDF);
            String notionKey = Content.generateKey("m1", FileSource.NOTION, "page-1", FileType.MD);

            // then
            assertThat(fileKey).isEqualTo("member/m1/file/c1-note.pdf");
            assertThat(notionKey).isEqualTo("member/m1/notion/page-1.md");
        }

        @Test
        void 이름에_슬래시가_있어도_key는_회원_디렉터리_계층을_벗어나지_않는다() {
            // when
            String key = Content.generateKey("m1", FileSource.FILE, "c1-a/b/c", FileType.PDF);

            // then
            assertThat(key).isEqualTo("member/m1/file/c1-a_b_c.pdf");
        }

        @Test
        void 이름에_백슬래시가_있어도_안전한_문자로_치환된다() {
            // when
            String key = Content.generateKey("m1", FileSource.FILE, "c1-a\\b", FileType.PDF);

            // then
            assertThat(key).isEqualTo("member/m1/file/c1-a_b.pdf");
        }

        @Test
        void URL_예약문자와_제어문자는_치환되고_한글_공백_괄호는_보존된다() {
            // when
            String key = Content.generateKey("m1", FileSource.FILE, "c1-정리 노트 (1) #final?\tv%", FileType.MD);

            // then
            assertThat(key).isEqualTo("member/m1/file/c1-정리 노트 (1) _final__v_.md");
        }

        @Test
        void 이름의_앞뒤_공백은_잘라낸다() {
            // when
            String key = Content.generateKey("m1", FileSource.FILE, "  c1-note  ", FileType.MD);

            // then
            assertThat(key).isEqualTo("member/m1/file/c1-note.md");
        }

        @Test
        void NFD_이름으로_만든_key는_NFC_이름으로_만든_key와_같다() {
            // given — presign·complete 가 각각 계산하는 key 가 정규형과 무관하게 일치해야 한다
            String nfdName = "c1-\u1105\u1172\u1109\u1165\u11BC";
            String nfcName = "c1-\uB958\uC131";

            // when
            String nfdKey = Content.generateKey("m1", FileSource.FILE, nfdName, FileType.PDF);
            String nfcKey = Content.generateKey("m1", FileSource.FILE, nfcName, FileType.PDF);

            // then
            assertThat(nfdKey).isEqualTo(nfcKey).isEqualTo("member/m1/file/c1-\uB958\uC131.pdf");
        }

        @Test
        void 정제_후_이름이_비면_untitled로_대체된다() {
            // when
            String key = Content.generateKey("m1", FileSource.FILE, "   ", FileType.MD);

            // then
            assertThat(key).isEqualTo("member/m1/file/untitled.md");
        }
    }
}
