package kr.moondeuk.api.content.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.repository.ContentRepository;

// 서버 생성 마크다운 저장 — 키는 member/{id}/file/{이름}.md 로 결정적, 같은 이름이 있으면 레코드를 갱신한다(이름당 1개)
class TextFileSaveServiceTest {

    private final ContentRepository contentRepository = mock(ContentRepository.class);
    private final S3ContentWriter writer = mock(S3ContentWriter.class);
    private final TextFileSaveService service = new TextFileSaveService(contentRepository, writer);

    @Test
    void 새_이름이면_md_콘텐츠를_만들고_결정적_키로_업로드한다() {
        when(writer.upload(eq("member/m1/file/세계사.전사.md"), eq("# 1장\n본문"), eq("text/markdown")))
                .thenReturn("https://bucket/member/m1/file/세계사.전사.md");
        when(contentRepository.findAllByMemberIdAndFileType("m1", FileType.MD)).thenReturn(List.of());
        when(contentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        Content saved = service.saveMarkdown("m1", "세계사.전사", "# 1장\n본문");

        assertThat(saved.getName()).isEqualTo("세계사.전사.md");
        assertThat(saved.getFileType()).isEqualTo(FileType.MD);
        assertThat(saved.getFileSize()).isEqualTo("# 1장\n본문".getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        assertThat(saved.getUrl()).isEqualTo("https://bucket/member/m1/file/세계사.전사.md");
        assertThat(saved.isOwnedBy("m1")).isTrue();
    }

    @Test
    void 같은_이름의_md가_있으면_새_레코드_대신_기존_레코드의_크기와_URL을_갱신한다() {
        Content existing = Content.create("c1", "m1", "세계사.전사.md", FileType.MD, 10L, "https://old");
        when(writer.upload(any(), any(String.class), any())).thenReturn("https://new");
        when(contentRepository.findAllByMemberIdAndFileType("m1", FileType.MD))
                .thenReturn(List.of(Content.create("c0", "m1", "다른.md", FileType.MD, 1L, "https://x"), existing));
        when(contentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        Content saved = service.saveMarkdown("m1", "세계사.전사", "갱신된 본문");

        ArgumentCaptor<Content> captor = ArgumentCaptor.forClass(Content.class);
        verify(contentRepository).save(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo("c1");
        assertThat(saved.getId()).isEqualTo("c1");
        assertThat(saved.getUrl()).isEqualTo("https://new");
        assertThat(saved.getFileSize()).isEqualTo("갱신된 본문".getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
    }

    @Test
    void NFD_baseName이라도_NFC로_저장된_같은_이름의_md가_있으면_새_레코드_대신_기존_레코드를_갱신한다() {
        // given — 기존 행은 완성형(NFC) "류성.md", 요청 baseName 은 자모 분리형(NFD)
        Content existing = Content.create("c1", "m1", "\uB958\uC131.md", FileType.MD, 10L, "https://old");
        when(writer.upload(eq("member/m1/file/\uB958\uC131.md"), any(String.class), any())).thenReturn("https://new");
        when(contentRepository.findAllByMemberIdAndFileType("m1", FileType.MD)).thenReturn(List.of(existing));
        when(contentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // when
        Content saved = service.saveMarkdown("m1", "\u1105\u1172\u1109\u1165\u11BC", "본문");

        // then
        ArgumentCaptor<Content> captor = ArgumentCaptor.forClass(Content.class);
        verify(contentRepository).save(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo("c1");
        assertThat(saved.getName()).isEqualTo("\uB958\uC131.md");
        assertThat(saved.getUrl()).isEqualTo("https://new");
    }
}
