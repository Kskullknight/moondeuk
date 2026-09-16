package kr.moondeuk.api.review.generation.infrastructure.S3;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetUrlRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

// PAGE_PDF 파생물의 S3 저장 구현 — 모든 객체에 TTL 태그를 달아 라이프사이클 규칙으로 만료시킨다
// (경로 중간 와일드카드는 라이프사이클 필터가 지원하지 않으므로 태그 기준. 배포 필요사항: 태그 만료 규칙).
@Component
public class S3PdfSliceStore implements PdfSliceStore {

    static final String TTL_TAG = "ttl=chunking-preview";
    private static final String KEY_FORMAT = "member/%s/chunkingfile/%s/%s";

    private final S3Client s3Client;
    private final String bucket;
    private final ObjectMapper objectMapper;

    // ObjectMapper 빈이 없는 컨텍스트라 직접 생성한다 — manifest는 단순 필드 직렬화라 기본 설정으로 충분
    @Autowired
    public S3PdfSliceStore(S3Client s3Client, @Value("${app.s3.bucket}") String bucket) {
        this(s3Client, bucket, new ObjectMapper());
    }

    S3PdfSliceStore(S3Client s3Client, String bucket, ObjectMapper objectMapper) {
        this.s3Client = s3Client;
        this.bucket = bucket;
        this.objectMapper = objectMapper;
    }

    @Override
    public String storeSlice(String memberId, String previewId, int sliceIndex, byte[] pdfBytes) {
        String key = KEY_FORMAT.formatted(memberId, previewId, "slice-%d.pdf".formatted(sliceIndex));
        put(key, "application/pdf", pdfBytes);
        return key;
    }

    @Override
    public void storeManifest(String memberId, String previewId, List<PdfSliceArtifact> slices) {
        String key = KEY_FORMAT.formatted(memberId, previewId, "manifest.json");
        put(key, "application/json", manifestJson(slices));
    }

    // 재사용(후속 퀴즈 생성)에 필요한 필드만 싣는다 — previewText는 크기 때문에 제외
    private byte[] manifestJson(List<PdfSliceArtifact> slices) {
        List<Map<String, Object>> entries = slices.stream()
                .map(slice -> Map.<String, Object>of(
                        "pageStart", slice.pageStart(),
                        "pageEnd", slice.pageEnd(),
                        "pdfByteSize", slice.pdfByteSize(),
                        "s3Key", slice.s3Key()))
                .toList();
        try {
            return objectMapper.writeValueAsString(Map.of("slices", entries))
                    .getBytes(StandardCharsets.UTF_8);
        } catch (JsonProcessingException e) {
            throw new PdfProcessingException("manifest 직렬화에 실패했습니다", e);
        }
    }

    @Override
    public String urlOf(String s3Key) {
        return s3Client.utilities().getUrl(GetUrlRequest.builder().bucket(bucket).key(s3Key).build()).toString();
    }

    private void put(String key, String contentType, byte[] bytes) {
        try {
            s3Client.putObject(
                    PutObjectRequest.builder()
                            .bucket(bucket)
                            .key(key)
                            .contentType(contentType)
                            .tagging(TTL_TAG)
                            .build(),
                    RequestBody.fromBytes(bytes));
        } catch (Exception e) {
            throw new PdfProcessingException("PDF 파생물 S3 저장에 실패했습니다: " + key, e);
        }
    }
}
