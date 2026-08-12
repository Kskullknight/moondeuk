package kr.moondeuk.api.review.generation.infrastructure.S3;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class S3PdfSliceStoreTest {

    private static final String BUCKET = "test-bucket";

    private S3Client s3Client;
    private S3PdfSliceStore store;

    @BeforeEach
    void setUp() {
        s3Client = mock(S3Client.class);
        store = new S3PdfSliceStore(s3Client, BUCKET, new ObjectMapper());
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

    @Nested
    class 슬라이스_저장 {

        @Test
        void 프리픽스_규칙대로_키를_만들어_TTL_태그와_함께_올린다() {
            // when
            String key = store.storeSlice("member-1", "preview-1", 2, new byte[]{1, 2, 3});

            // then
            assertThat(key).isEqualTo("member/member-1/chunkingfile/preview-1/slice-2.pdf");
            PutObjectRequest request = capturedRequest();
            assertThat(request.bucket()).isEqualTo(BUCKET);
            assertThat(request.key()).isEqualTo(key);
            assertThat(request.contentType()).isEqualTo("application/pdf");
            assertThat(request.tagging()).isEqualTo("ttl=chunking-preview");
        }
    }

    @Nested
    class manifest_저장 {

        @Test
        void 재사용에_필요한_필드만_JSON으로_기록한다() throws IOException {
            // given — previewText는 크기가 커서 manifest에 싣지 않는다
            PdfSliceArtifact slice = new PdfSliceArtifact("본문 텍스트", 1, 3, 812L,
                    "member/member-1/chunkingfile/preview-1/slice-1.pdf");

            // when
            store.storeManifest("member-1", "preview-1", List.of(slice));

            // then
            PutObjectRequest request = capturedRequest();
            assertThat(request.key()).isEqualTo("member/member-1/chunkingfile/preview-1/manifest.json");
            assertThat(request.contentType()).isEqualTo("application/json");
            assertThat(request.tagging()).isEqualTo("ttl=chunking-preview");

            JsonNode manifest = new ObjectMapper().readTree(capturedBody());
            JsonNode entry = manifest.get("slices").get(0);
            assertThat(entry.get("pageStart").asInt()).isEqualTo(1);
            assertThat(entry.get("pageEnd").asInt()).isEqualTo(3);
            assertThat(entry.get("pdfByteSize").asLong()).isEqualTo(812L);
            assertThat(entry.get("s3Key").asText())
                    .isEqualTo("member/member-1/chunkingfile/preview-1/slice-1.pdf");
            assertThat(entry.has("previewText")).isFalse();
        }
    }
}
