package kr.moondeuk.api.shared.diagnostics;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HeapDumpUploaderTest {

    static final String BUCKET = "moondeuk-test";
    static final String PREFIX = "diagnostics/heap-dumps";
    static final byte[] FAKE_HPROF = "JAVA PROFILE 1.0.2\0fake-heap-dump-bytes".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path workDir;

    S3Client s3Client;
    ListAppender<ILoggingEvent> logs;
    Logger logger;

    @BeforeEach
    void setUp() {
        s3Client = mock(S3Client.class);
        logger = (Logger) LoggerFactory.getLogger(HeapDumpUploader.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logs);
    }

    // 실제 HotSpotDiagnosticMXBean 대신 — 테스트 JVM 힙(수백 MB)을 실제로 쓰지 않고 고정 바이트만 남긴다
    HeapDumpUploader.HeapDumper fakeDumper() {
        return file -> Files.write(file, FAKE_HPROF);
    }

    @Nested
    class 덤프_업로드 {

        @Test
        void 덤프를_gzip_으로_압축해_프리픽스_아래_시각_키로_올리고_로컬_파일을_지운다() throws Exception {
            // given
            AtomicReference<byte[]> uploaded = new AtomicReference<>();
            when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                    .thenAnswer(invocation -> {
                        // 업로드 시점에 읽어야 한다 — 호출이 끝나면 로컬 파일이 지워진다
                        RequestBody body = invocation.getArgument(1);
                        try (InputStream in = body.contentStreamProvider().newStream()) {
                            uploaded.set(in.readAllBytes());
                        }
                        return PutObjectResponse.builder().build();
                    });
            HeapDumpUploader uploader = new HeapDumpUploader(fakeDumper(), s3Client, BUCKET, PREFIX, workDir);

            // when
            HeapDumpUploader.Result result = uploader.dumpAndUpload("old-gen-threshold");

            // then
            ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
            verify(s3Client).putObject(request.capture(), any(RequestBody.class));
            assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
            assertThat(request.getValue().key())
                    .matches(PREFIX + "/heap-\\d{8}T\\d{6}Z-old-gen-threshold\\.hprof\\.gz")
                    .isEqualTo(result.key());
            assertThat(request.getValue().contentType()).isEqualTo("application/gzip");
            assertThat(gunzip(uploaded.get())).isEqualTo(FAKE_HPROF);

            assertThat(result.hprofBytes()).isEqualTo(FAKE_HPROF.length);
            assertThat(result.gzipBytes()).isEqualTo(uploaded.get().length);
            assertThat(result.elapsedMs()).isGreaterThanOrEqualTo(0);
            try (var files = Files.list(workDir)) {
                assertThat(files).as("원본·압축본 모두 삭제").isEmpty();
            }
        }

        @Test
        void 완료_로그는_키와_크기만_담는다() {
            // given
            when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                    .thenReturn(PutObjectResponse.builder().build());
            HeapDumpUploader uploader = new HeapDumpUploader(fakeDumper(), s3Client, BUCKET, PREFIX, workDir);

            // when
            HeapDumpUploader.Result result = uploader.dumpAndUpload("startup");

            // then
            assertThat(logs.list).hasSize(1);
            ILoggingEvent event = logs.list.getFirst();
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                    .startsWith("힙 덤프 업로드 완료 [")
                    .contains("key=" + result.key(), "hprofBytes=" + FAKE_HPROF.length, "gzipBytes=", "elapsedMs=")
                    .doesNotContain(workDir.toString());   // 로컬 경로·덤프 내용은 남기지 않는다
        }

        @Test
        void 작업_디렉터리가_없으면_만든다() throws Exception {
            // given
            when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                    .thenReturn(PutObjectResponse.builder().build());
            Path nested = workDir.resolve("nested/heap-dumps");
            HeapDumpUploader uploader = new HeapDumpUploader(fakeDumper(), s3Client, BUCKET, PREFIX, nested);

            // when
            uploader.dumpAndUpload("startup");

            // then
            assertThat(nested).isDirectory();
            try (var files = Files.list(nested)) {
                assertThat(files).isEmpty();
            }
        }
    }

    @Nested
    class 실패_정리 {

        @Test
        void 덤프_자체가_실패하면_예외를_던지고_남긴_파일이_없다() throws Exception {
            // given
            HeapDumpUploader.HeapDumper failing = file -> {
                Files.write(file, new byte[]{1, 2, 3});   // 부분 파일을 남기고 죽는 경우
                throw new IOException("No space left on device");
            };
            HeapDumpUploader uploader = new HeapDumpUploader(failing, s3Client, BUCKET, PREFIX, workDir);

            // when & then
            assertThatThrownBy(() -> uploader.dumpAndUpload("startup"))
                    .isInstanceOf(HeapDumpUploader.HeapDumpException.class)
                    .hasMessageContaining("힙 덤프")
                    .hasCauseInstanceOf(IOException.class);
            try (var files = Files.list(workDir)) {
                assertThat(files).isEmpty();
            }
        }

        @Test
        void 업로드가_실패하면_예외를_던지고_압축본도_지운다() throws Exception {
            // given
            when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                    .thenThrow(new RuntimeException("AccessDenied"));
            HeapDumpUploader uploader = new HeapDumpUploader(fakeDumper(), s3Client, BUCKET, PREFIX, workDir);

            // when & then
            assertThatThrownBy(() -> uploader.dumpAndUpload("startup"))
                    .isInstanceOf(HeapDumpUploader.HeapDumpException.class)
                    .hasMessageContaining("업로드");
            try (var files = Files.list(workDir)) {
                assertThat(files).isEmpty();
            }
        }
    }

    static byte[] gunzip(byte[] gz) throws IOException {
        try (InputStream in = new GZIPInputStream(new java.io.ByteArrayInputStream(gz))) {
            return in.readAllBytes();
        }
    }
}
