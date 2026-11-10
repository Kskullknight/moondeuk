package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

// OpenJPEG CLI(opj_decompress, Debian libopenjp2-tools)로 낮은 해상도 단계만 디코드한다. JPEG 2000 은 웨이블릿 단계별로
// 저장돼 -r 로 위 단계를 아예 풀지 않는다 — 2192×3054 스캔 1/4 디코드가 0.5 vCPU 에서 쪽당 37ms(PDFBox 렌더 1,301ms, 2026-11-05).
// 바이너리가 없으면(로컬·테스트) 첫 실패에 꺼 두고 이후 빈 값만 돌려준다. 출력은 ImageIO 가 기본으로 읽는 BMP.
@Slf4j
@Component
public class OpenJpegDecoder implements JpxDecoder {

    private static final byte[] JP2_SIGNATURE = {0, 0, 0, 0x0C, 0x6A, 0x50, 0x20, 0x20};
    private static final byte[] J2K_SIGNATURE = {(byte) 0xFF, 0x4F, (byte) 0xFF, 0x51};

    private final String opjPath;
    private final long timeoutSeconds;
    private volatile boolean unavailable;

    public OpenJpegDecoder(@Value("${app.review.generation.pdf.rotation.jpx-direct.opj-path}") String opjPath,
                           @Value("${app.review.generation.pdf.rotation.jpx-direct.timeout-seconds}") long timeoutSeconds) {
        if (opjPath == null || opjPath.isBlank() || timeoutSeconds <= 0) {
            throw new IllegalArgumentException("jpx-direct 설정 오류: opjPath=" + opjPath + ", timeoutSeconds=" + timeoutSeconds);
        }
        this.opjPath = opjPath;
        this.timeoutSeconds = timeoutSeconds;
    }

    @Override
    public Optional<BufferedImage> decode(byte[] jpx, int reduce) {
        String extension = extensionOf(jpx);
        if (unavailable || extension == null || reduce < 0) {
            return Optional.empty();
        }
        Path dir = null;
        try {
            dir = Files.createTempDirectory("jpx-");
            Path input = dir.resolve("in." + extension);
            Path output = dir.resolve("out.bmp");
            Files.write(input, jpx);
            ProcessBuilder builder = new ProcessBuilder(opjPath, "-i", input.toString(), "-o", output.toString(),
                    "-r", String.valueOf(reduce));
            builder.redirectErrorStream(true);
            builder.redirectOutput(dir.resolve("opj.log").toFile());
            Process process;
            try {
                process = builder.start();
            } catch (IOException e) {
                unavailable = true;
                log.warn("opj_decompress 를 실행할 수 없어 JPX 직접 디코드를 끈다 — PDFBox 렌더로 대체 [path={}]: {}", opjPath,
                        e.toString());
                return Optional.empty();
            }
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
                log.warn("JPX 직접 디코드 시간 초과({}초) — 렌더로 대체", timeoutSeconds);
                return Optional.empty();
            }
            if (process.exitValue() != 0 || !Files.exists(output)) {
                log.debug("JPX 직접 디코드 실패 [exit={}, reduce={}] — 렌더로 대체", process.exitValue(), reduce);
                return Optional.empty();
            }
            return Optional.ofNullable(ImageIO.read(output.toFile()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (IOException e) {
            log.debug("JPX 직접 디코드 입출력 실패 — 렌더로 대체: {}", e.toString());
            return Optional.empty();
        } finally {
            deleteQuietly(dir);
        }
    }

    // opj_decompress 는 확장자로 입력 형식을 고른다 — PDF 의 JPXDecode 스트림은 JP2 상자이거나 맨 코드스트림(J2K)이다
    static String extensionOf(byte[] data) {
        if (startsWith(data, JP2_SIGNATURE)) {
            return "jp2";
        }
        if (startsWith(data, J2K_SIGNATURE)) {
            return "j2k";
        }
        return null;
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data == null || data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        } catch (IOException ignored) {
            // 임시 디렉터리 정리 실패는 판정 결과와 무관하다
        }
    }
}
