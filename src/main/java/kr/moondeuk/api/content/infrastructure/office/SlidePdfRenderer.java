package kr.moondeuk.api.content.infrastructure.office;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.SourceConversionException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

// ppt·pptx를 LibreOffice(soffice --headless)로 PDF 변환한다 — POI+Java2D 자체 렌더링(DEV-475)을 대체.
// 이유(2026-09-23 prod 145쪽·28MB PPTX 실사례):
//   - POI는 표·도형 재현이 부정확하고(행 겹침), 산출물이 통짜 JPEG라 텍스트 레이어가 없다.
//   - POI는 슬라이드 사진을 원본 해상도로 매번 디코드해 JVM 힙을 순간 수백 MB 잠식했다.
//   - LibreOffice는 별도 프로세스라 JVM 힙과 무관하고(동일 파일 피크 RSS ~700MB), 실제 텍스트가 남는다.
// 전제: 컨테이너에 libreoffice-impress와 한글 OS 폰트가 설치되어 있어야 한다(Dockerfile).
// 원본 글꼴(Pretendard 등)이 없으면 설치된 한글 글꼴로 대체되어 줄바꿈이 다소 달라질 수 있다.
@Component
public class SlidePdfRenderer {

    public record RenderedPdf(byte[] bytes, int pageCount) {
    }

    private final String sofficePath;
    private final Duration timeout;

    public SlidePdfRenderer(@Value("${app.content.slide-render.soffice-path}") String sofficePath,
                            @Value("${app.content.slide-render.timeout-seconds}") long timeoutSeconds) {
        if (sofficePath == null || sofficePath.isBlank() || timeoutSeconds <= 0) {
            throw new IllegalArgumentException("슬라이드 변환 설정이 잘못되었습니다: sofficePath=" + sofficePath
                    + ", timeoutSeconds=" + timeoutSeconds);
        }
        this.sofficePath = sofficePath;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
    }

    public RenderedPdf render(FileType fileType, byte[] bytes) {
        if (fileType != FileType.PPT && fileType != FileType.PPTX) {
            throw new IllegalArgumentException("슬라이드 형식이 아닙니다: " + fileType);
        }
        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("slide-render-");
            Path source = workDir.resolve("source." + fileType.extension());
            Files.write(source, bytes);
            convert(fileType, workDir, source);
            Path pdf = workDir.resolve("source.pdf");
            if (Files.notExists(pdf)) {
                // 손상·암호화 파일이면 soffice가 결과 없이 정상 종료하기도 한다 — "변환 불가" 한 가지로 안내한다
                throw new SourceConversionException(fileType, "변환 결과 없음", null);
            }
            byte[] pdfBytes = Files.readAllBytes(pdf);
            int pageCount = pageCountOf(pdfBytes);
            if (pageCount == 0) {
                throw new SourceConversionException(fileType, "슬라이드 없음", null);
            }
            return new RenderedPdf(pdfBytes, pageCount);
        } catch (SourceConversionException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new SourceConversionException(fileType, "렌더링 실패", e);
        } finally {
            if (workDir != null) {
                deleteQuietly(workDir);
            }
        }
    }

    // soffice는 사용자 프로필 디렉터리를 잠가 동시 실행이 막힌다 — 호출마다 작업 디렉터리 안 임시
    // 프로필(-env:UserInstallation)을 쓰면 병렬 변환도 서로 간섭하지 않는다.
    private void convert(FileType fileType, Path workDir, Path source) throws IOException {
        Path log = workDir.resolve("soffice.log");
        ProcessBuilder builder = new ProcessBuilder(
                sofficePath, "--headless", "--norestore", "--nolockcheck",
                "-env:UserInstallation=" + workDir.resolve("profile").toUri(),
                "--convert-to", "pdf", "--outdir", workDir.toString(), source.toString());
        builder.redirectErrorStream(true);
        builder.redirectOutput(log.toFile());
        Process process = builder.start();
        try {
            if (!process.waitFor(timeout.toSeconds(), TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new SourceConversionException(fileType, "변환 시간 초과(" + timeout.toSeconds() + "초)", null);
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new SourceConversionException(fileType, "변환 중단", e);
        }
        if (process.exitValue() != 0) {
            throw new SourceConversionException(fileType,
                    "soffice 종료 코드 " + process.exitValue() + ": " + tailOf(log), null);
        }
    }

    private static int pageCountOf(byte[] pdfBytes) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdfBytes)) {
            return document.getNumberOfPages();
        }
    }

    private static String tailOf(Path log) {
        try {
            String text = Files.readString(log).strip();
            return text.length() <= 500 ? text : text.substring(text.length() - 500);
        } catch (IOException e) {
            return "(로그 없음)";
        }
    }

    private static void deleteQuietly(Path dir) {
        try {
            FileSystemUtils.deleteRecursively(dir);
        } catch (IOException ignored) {
            // 임시 디렉터리 정리는 부수 작업 — 실패해도 변환 결과를 가리지 않는다
        }
    }
}
