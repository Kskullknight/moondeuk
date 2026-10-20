package kr.moondeuk.api.content.infrastructure.office;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import kr.moondeuk.api.content.domain.FileType;

// soffice 동시 실행 상한 — 실제 LibreOffice 대신 겹침을 기록하는 가짜 soffice 스크립트로 잰다(soffice 없는 환경에서도 돈다).
// 가짜는 잠금 디렉터리를 만들고(이미 있으면 겹침 기록) 잠시 쉰 뒤 준비된 PDF 를 --outdir 에 놓는다
class OfficePdfRendererConcurrencyTest {

    @TempDir
    Path dir;

    private static final byte[] DOCX = {0x50, 0x4B, 0x03, 0x04, 0, 0};

    private Path fakeSoffice() throws IOException {
        Path pdf = dir.resolve("fixture.pdf");
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            document.save(pdf.toFile());
        }
        Path script = dir.resolve("soffice");
        Files.writeString(script, """
                #!/bin/sh
                out=""
                while [ $# -gt 0 ]; do
                  if [ "$1" = "--outdir" ]; then out="$2"; fi
                  shift
                done
                mkdir "%1$s/lock" 2>/dev/null || echo overlap >> "%1$s/overlaps"
                sleep 0.3
                rmdir "%1$s/lock" 2>/dev/null
                cp "%2$s" "$out/source.pdf"
                """.formatted(dir, pdf));
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        return script;
    }

    private void renderConcurrently(OfficePdfRenderer renderer, int count) throws InterruptedException {
        CountDownLatch done = new CountDownLatch(count);
        List<Throwable> failures = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Thread.ofVirtual().start(() -> {
                try {
                    renderer.render(FileType.DOCX, DOCX);
                } catch (Throwable t) {
                    synchronized (failures) {
                        failures.add(t);
                    }
                } finally {
                    done.countDown();
                }
            });
        }
        done.await();
        assertThat(failures).isEmpty();
    }

    @Test
    void 상한이_1이면_soffice가_겹쳐_돌지_않는다() throws Exception {
        // given: 업로드 변환과 단계 생성의 docx 렌더가 같은 컨테이너 램(soffice 피크 ~700MB)을 쓴다
        OfficePdfRenderer renderer = new OfficePdfRenderer(fakeSoffice().toString(), 30, 1);

        // when
        renderConcurrently(renderer, 3);

        // then
        assertThat(dir.resolve("overlaps")).doesNotExist();
    }

    @Test
    void 상한이_0이면_제한하지_않는다() throws Exception {
        // given: 기본값(0)은 기존 동작 그대로 — 동시 업로드는 동시에 변환된다
        OfficePdfRenderer renderer = new OfficePdfRenderer(fakeSoffice().toString(), 30, 0);

        // when
        renderConcurrently(renderer, 3);

        // then
        assertThat(dir.resolve("overlaps")).exists();
    }
}
