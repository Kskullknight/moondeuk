package kr.moondeuk.api.content.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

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
            String key1 = Content.generateKey("m1", "c1", FileSource.FILE, "note", FileType.PDF);
            String key2 = Content.generateKey("m1", "c1", FileSource.FILE, "note", FileType.PDF);

            // then
            assertThat(key1).isEqualTo(key2);
        }

        @Test
        void key에_contentId가_포함돼_유일성을_보장한다() {
            // when
            String key = Content.generateKey("m1", "c1", FileSource.FILE, "note", FileType.PDF);

            // then
            assertThat(key).isEqualTo("m1/file/c1-note.pdf");
        }
    }
}
