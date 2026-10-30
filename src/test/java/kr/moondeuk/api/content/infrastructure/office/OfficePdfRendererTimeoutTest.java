package kr.moondeuk.api.content.infrastructure.office;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.SourceConversionException;

// 시간 초과 시 soffice 정리 — 실제 soffice 는 셸 스크립트가 oosplash 로 exec 되고 변환 본체(soffice.bin)는 그 자식이라,
// 부모만 죽이면 본체가 고아로 남아 램을 계속 쓴다(2026-10-20 런타임 이미지에서 확인). 같은 구조의 가짜로 잰다
class OfficePdfRendererTimeoutTest {

    @TempDir
    Path dir;

    private static final byte[] DOCX = {0x50, 0x4B, 0x03, 0x04, 0, 0};

    private Path fakeHangingSoffice() throws IOException {
        Path script = dir.resolve("soffice");
        Files.writeString(script, """
                #!/bin/sh
                out=""
                while [ $# -gt 0 ]; do
                  if [ "$1" = "--outdir" ]; then out="$2"; fi
                  shift
                done
                echo "$out" > "%1$s/workdir"
                sleep 300 &
                echo $! > "%1$s/child"
                wait
                """.formatted(dir));
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        return script;
    }

    private Optional<ProcessHandle> child() throws IOException {
        Path pidFile = dir.resolve("child");
        if (Files.notExists(pidFile)) {
            return Optional.empty();
        }
        return ProcessHandle.of(Long.parseLong(Files.readString(pidFile).strip()));
    }

    @AfterEach
    void killLeftovers() throws IOException {
        child().ifPresent(ProcessHandle::destroyForcibly);
    }

    @Test
    void 시간_초과면_변환_본체_자식까지_죽인다() throws Exception {
        // given
        OfficePdfRenderer renderer = new OfficePdfRenderer(fakeHangingSoffice().toString(), 1, 1);

        // when
        assertThatThrownBy(() -> renderer.render(FileType.DOCX, DOCX))
                .isInstanceOf(SourceConversionException.class)
                .hasMessageContaining("시간 초과");

        // then: 자식이 떴던 것은 확인하고, 살아 있는 자식은 없어야 한다(죽어서 회수되면 핸들이 아예 없다)
        assertThat(dir.resolve("child")).exists();
        assertThat(child().filter(ProcessHandle::isAlive)).isEmpty();
    }

    @Test
    void 시간_초과여도_작업_디렉터리를_지운다() throws Exception {
        // given
        OfficePdfRenderer renderer = new OfficePdfRenderer(fakeHangingSoffice().toString(), 1, 1);

        // when
        assertThatThrownBy(() -> renderer.render(FileType.DOCX, DOCX))
                .isInstanceOf(SourceConversionException.class);

        // then
        Path workDir = Path.of(Files.readString(dir.resolve("workdir")).strip());
        assertThat(workDir).doesNotExist();
    }
}
