package kr.moondeuk.api.content.infrastructure.office;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.SourceConversionException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

// ppt·pptx(업로드)와 doc·docx(단계 생성 경로, DEV-627)를 LibreOffice(soffice --headless)로 PDF 변환한다 — POI+Java2D 자체 렌더링(DEV-475)을 대체.
// 이유(2026-09-23 prod 145쪽·28MB PPTX 실사례):
//   - POI는 표·도형 재현이 부정확하고(행 겹침), 산출물이 통짜 JPEG라 텍스트 레이어가 없다.
//   - POI는 슬라이드 사진을 원본 해상도로 매번 디코드해 JVM 힙을 순간 수백 MB 잠식했다.
//   - LibreOffice는 별도 프로세스라 JVM 힙과 무관하고(동일 파일 피크 RSS ~700MB), 실제 텍스트가 남는다.
// 전제: 컨테이너에 libreoffice-impress·libreoffice-writer와 한글 OS 폰트가 설치되어 있어야 한다(Dockerfile).
// 오피스 컨테이너(ZIP=OOXML, OLE2=구형)가 아닌 바이트는 soffice 에 넘기지 않는다 — Writer 가 있으면 깨진 바이트를 일반 텍스트 문서로 열어
// 쓰레기 PDF 를 만든다(2026-10-19 확인). 형식 판정은 soffice 의 내용 감지에 맡긴다 — 입력 필터를 확장자로 고정하면 실제 형식과 확장자가
// 다른 파일(OOXML 인 .ppt 등)이 거절된다.
// 원본 글꼴(Pretendard 등)이 없으면 설치된 한글 글꼴로 대체되어 줄바꿈이 다소 달라질 수 있다.
@Component
public class OfficePdfRenderer {

    public record RenderedPdf(byte[] bytes, int pageCount) {
    }

    private static final Set<FileType> OFFICE_TYPES = EnumSet.of(FileType.PPT, FileType.PPTX, FileType.DOC,
            FileType.DOCX);
    private static final byte[] ZIP_MAGIC = {0x50, 0x4B, 0x03, 0x04};
    private static final byte[] OLE2_MAGIC = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0};
    private static final long KILL_WAIT_SECONDS = 5;

    private final String sofficePath;
    private final Duration timeout;
    // soffice 동시 실행 상한 — 프로세스마다 피크 ~700MB 라 업로드 변환과 단계 생성의 docx 렌더가 겹치면 2GB 태스크가 OOMKill 될 수 있다.
    // null 이면 제한 없음(설정 0, 기존 동작). 다른 퍼밋 안쪽에서만 잡히는 가장 안쪽 문턱이라 데드락이 없다
    private final Semaphore permits;

    public OfficePdfRenderer(String sofficePath, long timeoutSeconds) {
        this(sofficePath, timeoutSeconds, 0);
    }

    @Autowired
    public OfficePdfRenderer(@Value("${app.content.slide-render.soffice-path}") String sofficePath,
                             @Value("${app.content.slide-render.timeout-seconds}") long timeoutSeconds,
                             @Value("${app.content.slide-render.max-concurrency}") int maxConcurrency) {
        if (sofficePath == null || sofficePath.isBlank() || timeoutSeconds <= 0 || maxConcurrency < 0) {
            throw new IllegalArgumentException("슬라이드 변환 설정이 잘못되었습니다: sofficePath=" + sofficePath
                    + ", timeoutSeconds=" + timeoutSeconds + ", maxConcurrency=" + maxConcurrency);
        }
        this.sofficePath = sofficePath;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        this.permits = maxConcurrency == 0 ? null : new Semaphore(maxConcurrency, true);
    }

    public RenderedPdf render(FileType fileType, byte[] bytes) {
        if (!OFFICE_TYPES.contains(fileType)) {
            throw new IllegalArgumentException("오피스 형식이 아닙니다: " + fileType);
        }
        if (!isOfficeContainer(bytes)) {
            throw new SourceConversionException(fileType, "오피스 문서 형식 아님", null);
        }
        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("office-render-");
            Path source = workDir.resolve("source." + fileType.extension());
            Files.write(source, bytes);
            convertLimited(fileType, workDir, source);
            Path pdf = workDir.resolve("source.pdf");
            if (Files.notExists(pdf)) {
                // 손상·암호화 파일이면 soffice가 결과 없이 정상 종료하기도 한다 — "변환 불가" 한 가지로 안내한다
                throw new SourceConversionException(fileType, "변환 결과 없음", null);
            }
            byte[] pdfBytes = Files.readAllBytes(pdf);
            int pageCount = pageCountOf(pdfBytes);
            if (pageCount == 0) {
                throw new SourceConversionException(fileType, "쪽 없음", null);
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
    // OOXML(pptx·docx)은 ZIP(PK\3\4), 구형(ppt·doc)·암호화 OOXML 은 OLE2(D0 CF 11 E0) — 둘 중 하나면 확장자와 무관하게 통과
    static boolean isOfficeContainer(byte[] bytes) {
        return startsWith(bytes, ZIP_MAGIC) || startsWith(bytes, OLE2_MAGIC);
    }

    private static boolean startsWith(byte[] bytes, byte[] magic) {
        if (bytes == null || bytes.length < magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if (bytes[i] != magic[i]) {
                return false;
            }
        }
        return true;
    }

    private void convertLimited(FileType fileType, Path workDir, Path source) throws IOException {
        if (permits == null) {
            convert(fileType, workDir, source);
            return;
        }
        try {
            permits.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SourceConversionException(fileType, "변환 대기 중단", e);
        }
        try {
            convert(fileType, workDir, source);
        } finally {
            permits.release();
        }
    }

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
                destroyTree(process);
                throw new SourceConversionException(fileType, "변환 시간 초과(" + timeout.toSeconds() + "초)", null);
            }
        } catch (InterruptedException e) {
            destroyTree(process);
            Thread.currentThread().interrupt();
            throw new SourceConversionException(fileType, "변환 중단", e);
        }
        if (process.exitValue() != 0) {
            throw new SourceConversionException(fileType,
                    "soffice 종료 코드 " + process.exitValue() + ": " + tailOf(log), null);
        }
    }

    // 띄운 프로세스는 oosplash(soffice 셸 스크립트가 exec)이고 변환 본체 soffice.bin 은 그 자식이다 — 부모만 죽이면 본체가
    // 고아로 남아 램(~700MB)을 쓰고, 퍼밋은 이미 풀려 동시 실행 상한도 뚫린다(2026-10-20 런타임 이미지에서 확인).
    // 부모가 죽으면 자식이 init 으로 넘어가 자손으로 안 잡히므로 목록을 먼저 뜬다. 퍼밋 반납·작업 디렉터리 삭제 전에 종료를 기다린다
    private static void destroyTree(Process process) {
        List<ProcessHandle> tree = new ArrayList<>(process.descendants().toList());
        tree.add(process.toHandle());
        tree.forEach(ProcessHandle::destroyForcibly);
        for (ProcessHandle handle : tree) {
            try {
                handle.onExit().get(KILL_WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (ExecutionException | TimeoutException ignored) {
                // SIGKILL 은 무시될 수 없다 — 기다림이 끝나지 않아도 남은 정리는 계속한다
            }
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
