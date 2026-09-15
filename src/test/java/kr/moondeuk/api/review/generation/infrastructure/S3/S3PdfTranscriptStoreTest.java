package kr.moondeuk.api.review.generation.infrastructure.S3;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import kr.moondeuk.api.review.generation.infrastructure.ai.transcribe.PdfTranscript;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class S3PdfTranscriptStoreTest {

    private static final String BUCKET = "test-bucket";

    private S3Client s3Client;
    private S3PdfTranscriptStore store;

    @BeforeEach
    void setUp() {
        s3Client = mock(S3Client.class);
        store = new S3PdfTranscriptStore(s3Client, BUCKET, new ObjectMapper());
    }

    private PutObjectRequest capturedRequest() {
        ArgumentCaptor<PutObjectRequest> captor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(captor.capture(), ArgumentCaptor.forClass(RequestBody.class).capture());
        return captor.getValue();
    }

    private byte[] capturedBody() throws IOException {
        ArgumentCaptor<RequestBody> captor = ArgumentCaptor.forClass(RequestBody.class);
        verify(s3Client).putObject(ArgumentCaptor.forClass(PutObjectRequest.class).capture(), captor.capture());
        try (InputStream in = captor.getValue().contentStreamProvider().newStream()) {
            return in.readAllBytes();
        }
    }

    private static PdfTranscript transcript() {
        return new PdfTranscript("nova-123", 5, 1,
                List.of(new PdfTranscript.Page(1, 5, "1페이지 본문"), new PdfTranscript.Page(5, 9, "6페이지 본문")));
    }

    @Nested
    class 저장 {

        @Test
        void 키_규칙대로_JSON으로_올린다() throws IOException {
            // when
            store.save("m", "c1", "p5-o1-nova-123", transcript());

            // then
            PutObjectRequest request = capturedRequest();
            assertThat(request.bucket()).isEqualTo(BUCKET);
            assertThat(request.key()).isEqualTo("member/m/transcript/c1/p5-o1-nova-123/transcript.json");
            assertThat(request.contentType()).isEqualTo("application/json");
            assertThat(request.tagging()).isEqualTo("ttl=transcript-cache");

            JsonNode json = new ObjectMapper().readTree(capturedBody());
            assertThat(json.get("pages").get(0).get("text").asText()).isEqualTo("1페이지 본문");
        }
    }

    @Nested
    class 조회 {

        @Test
        void NoSuchKey면_빈_값이다() {
            // given
            when(s3Client.getObjectAsBytes(any(GetObjectRequest.class)))
                    .thenThrow(NoSuchKeyException.builder().message("no such key").build());

            // when & then
            assertThat(store.load("m", "c1", "p5-o1-nova-123")).isEmpty();
        }

        @Test
        void 저장한_JSON을_그대로_복원한다() {
            // given
            PdfTranscript original = transcript();
            byte[] bytes;
            try {
                bytes = new ObjectMapper().writeValueAsBytes(original);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            when(s3Client.getObjectAsBytes(any(GetObjectRequest.class)))
                    .thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), bytes));

            // when
            Optional<PdfTranscript> loaded = store.load("m", "c1", "p5-o1-nova-123");

            // then
            assertThat(loaded).contains(original);
        }

        @Test
        void 알_수_없는_필드가_있어도_역직렬화한다() throws IOException {
            // given — chunks→pages 개명 전 과거 캐시 페이로드처럼 알 수 없는 필드가 섞여도 무시한다(I2)
            byte[] bytes = ("{\"modelId\":\"nova-123\",\"pagesPerChunk\":5,\"overlapPages\":1,"
                    + "\"pages\":[{\"pageStart\":1,\"pageEnd\":5,\"text\":\"본문\"}],\"chunks\":[]}")
                    .getBytes(StandardCharsets.UTF_8);
            when(s3Client.getObjectAsBytes(any(GetObjectRequest.class)))
                    .thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), bytes));

            // when
            Optional<PdfTranscript> loaded = store.load("m", "c1", "p5-o1-nova-123");

            // then
            assertThat(loaded).isPresent();
            assertThat(loaded.get().pages()).extracting(PdfTranscript.Page::text).containsExactly("본문");
        }
    }
}
