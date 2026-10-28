package kr.moondeuk.api.shared.diagnostics;

import com.sun.management.HotSpotDiagnosticMXBean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.zip.GZIPOutputStream;

/**
 * JVM 힙 덤프(.hprof)를 프로세스 안에서 떠서 gzip 후 S3 에 올리는 진단 도구 — 운영 상주 힙 누수 원인 규명용(DEV-625).
 *
 * 운영 이미지(JRE)에는 jcmd·jmap 이 없고 ECS exec 도 꺼져 있으며, actuator heapdump 는 공개 ALB 뒤라 노출할 수 없다.
 * 히스토그램(DEV-620, {@link HeapHistogramScheduler})이 "무엇이 느는가"를 알려줬다면, 덤프는 "누가 붙들고 있는가"
 * (GC root 까지의 참조 경로)를 MAT 로 볼 수 있게 한다.
 *
 * - 덤프는 live 객체만(Full GC 선행). 수백 MB 가 될 수 있으므로 힙에 올리지 않고 파일 → 스트리밍 gzip → {@code RequestBody.fromFile} 로만 다룬다.
 * - 성공·실패와 무관하게 로컬 파일은 지운다(Fargate 임시 디스크 누적 방지). 실패는 {@link HeapDumpException} 으로 던지고 호출자가 로그를 남긴다.
 * - 덤프에는 메모리 전체(비밀키·토큰 포함)가 담긴다. 로그에는 키·크기·소요만 남기고, 버킷은 비공개 유지, 분석 후 객체를 지운다.
 * - 덤프 동안 JVM 이 완전히 멈춘다(0.5 vCPU, live 힙 130MB 기준 수 초~수십 초). ALB 헬스체크(15s×3회) 안에 끝나야 하므로 트리거 임계치를 낮게 둔다.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.diagnostics.heap-dump.enabled", havingValue = "true")
public class HeapDumpUploader {

    private static final DateTimeFormatter KEY_TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    /** 덤프 쓰기 seam — 운영은 HotSpotDiagnosticMXBean, 테스트는 고정 바이트. */
    @FunctionalInterface
    interface HeapDumper {
        void dump(Path file) throws Exception;
    }

    public record Result(String key, long hprofBytes, long gzipBytes, long elapsedMs) {
    }

    public static class HeapDumpException extends RuntimeException {
        HeapDumpException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final HeapDumper dumper;
    private final S3Client s3Client;
    private final String bucket;
    private final String keyPrefix;
    private final Path workDir;

    @Autowired
    public HeapDumpUploader(S3Client s3Client,
                            @Value("${app.s3.bucket}") String bucket,
                            @Value("${app.diagnostics.heap-dump.s3-key-prefix}") String keyPrefix,
                            @Value("${app.diagnostics.heap-dump.work-dir}") String workDir) {
        this(HeapDumpUploader::dumpLiveHeap, s3Client, bucket, keyPrefix, Path.of(workDir));
    }

    HeapDumpUploader(HeapDumper dumper, S3Client s3Client, String bucket, String keyPrefix, Path workDir) {
        this.dumper = dumper;
        this.s3Client = s3Client;
        this.bucket = bucket;
        this.keyPrefix = stripTrailingSlash(keyPrefix);
        this.workDir = workDir;
    }

    /**
     * 덤프 → gzip → 업로드 → 로컬 삭제. {@code reason} 은 키 접미사로 들어가 어느 트리거가 뜬 덤프인지 구분한다.
     */
    public Result dumpAndUpload(String reason) {
        long start = System.nanoTime();
        String baseName = "heap-" + KEY_TIMESTAMP.format(Instant.now()) + "-" + reason;
        Path hprof = workDir.resolve(baseName + ".hprof");
        Path gzip = workDir.resolve(baseName + ".hprof.gz");
        try {
            createWorkDir();
            long hprofBytes = dump(hprof);
            long gzipBytes = compress(hprof, gzip);
            deleteQuietly(hprof);                       // 압축본만 남겨 디스크 피크를 줄인다
            String key = upload(gzip);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            log.warn("힙 덤프 업로드 완료 [key={}, hprofBytes={}, gzipBytes={}, elapsedMs={}]", key, hprofBytes, gzipBytes, elapsedMs);
            return new Result(key, hprofBytes, gzipBytes, elapsedMs);
        } finally {
            deleteQuietly(hprof);
            deleteQuietly(gzip);
        }
    }

    private void createWorkDir() {
        try {
            Files.createDirectories(workDir);
        } catch (IOException e) {
            throw new HeapDumpException("힙 덤프 작업 디렉터리 생성에 실패했습니다", e);
        }
    }

    private long dump(Path hprof) {
        try {
            dumper.dump(hprof);
            return Files.size(hprof);
        } catch (Exception e) {
            throw new HeapDumpException("힙 덤프 쓰기에 실패했습니다", e);
        }
    }

    private static long compress(Path hprof, Path gzip) {
        try (InputStream in = Files.newInputStream(hprof);
             OutputStream out = new GZIPOutputStream(Files.newOutputStream(gzip), 1 << 16)) {
            in.transferTo(out);
        } catch (IOException e) {
            throw new HeapDumpException("힙 덤프 압축에 실패했습니다", e);
        }
        try {
            return Files.size(gzip);
        } catch (IOException e) {
            throw new HeapDumpException("힙 덤프 압축본 크기 확인에 실패했습니다", e);
        }
    }

    private String upload(Path gzip) {
        String key = keyPrefix + "/" + gzip.getFileName();
        try {
            s3Client.putObject(
                    PutObjectRequest.builder().bucket(bucket).key(key).contentType("application/gzip").build(),
                    RequestBody.fromFile(gzip));
            return key;
        } catch (Exception e) {
            throw new HeapDumpException("힙 덤프 업로드에 실패했습니다. key=" + key, e);
        }
    }

    // HotSpotDiagnosticMXBean.dumpHeap 은 대상 파일이 이미 있으면 거부한다 — 이름에 초 단위 시각이 있어 충돌하지 않는다
    private static void dumpLiveHeap(Path file) throws IOException {
        ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).dumpHeap(file.toString(), true);
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("힙 덤프 임시 파일 삭제 실패 [file={}]", file.getFileName(), e);
        }
    }

    private static String stripTrailingSlash(String prefix) {
        return prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
    }
}
