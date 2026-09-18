package kr.moondeuk.api.review.generation.infrastructure.S3;

import java.io.IOException;
import java.util.Optional;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.exception.S3DownloadException;
import kr.moondeuk.api.review.generation.infrastructure.ai.transcribe.PdfTranscript;
import kr.moondeuk.api.review.generation.infrastructure.ai.transcribe.PdfTranscriptStore;

// PDF 텍스트 변환 결과(DEV-422)의 S3 캐시 구현 — PAGE_PDF 파생물(S3PdfSliceStore)과 같은 TTL 태그 패턴을 쓴다(I3, 값은 별도).
// 프로필(페이지 창·모델·파일 크기)이 같은 한 재업로드 전까지 계속 유효해야 재생성 때 재변환을 피할 수 있다.
// 라이프사이클 규칙 배선·탈퇴 시 prefix 삭제는 이 태그를 기준으로 한 후속 작업(컨트롤러 판정).
@Component
public class S3PdfTranscriptStore implements PdfTranscriptStore {

    static final String TTL_TAG = "ttl=transcript-cache";
    private static final String KEY_FORMAT = "member/%s/transcript/%s/%s/transcript.json";

    private final S3Client s3Client;
    private final String bucket;
    private final ObjectMapper objectMapper;

    // ObjectMapper 빈이 없는 컨텍스트라 직접 생성한다 — S3PdfSliceStore와 동일 컨벤션
    @Autowired
    public S3PdfTranscriptStore(S3Client s3Client, @Value("${app.s3.bucket}") String bucket) {
        this(s3Client, bucket, new ObjectMapper());
    }

    // 캐시 페이로드에 필드가 늘거나 줄어도(예: 개명 전 저장분) 역직렬화가 깨지지 않게 허용한다(I2) —
    // 실패로 남는 캐시는 서비스가 미스로 처리해 무시한다
    S3PdfTranscriptStore(S3Client s3Client, String bucket, ObjectMapper objectMapper) {
        this.s3Client = s3Client;
        this.bucket = bucket;
        this.objectMapper = objectMapper;
        this.objectMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    @Override
    public Optional<PdfTranscript> load(String memberId, String contentId, String profile) {
        String key = KEY_FORMAT.formatted(memberId, contentId, profile);
        byte[] bytes;
        try {
            bytes = s3Client.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build())
                    .asByteArray();
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (AwsServiceException e) {
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            String errorCode = e.awsErrorDetails() != null && e.awsErrorDetails().errorCode() != null
                    ? e.awsErrorDetails().errorCode() : "UNKNOWN";
            throw new S3DownloadException(errorCode, e.statusCode(), e);
        } catch (Exception e) {
            throw new S3DownloadException(e);
        }
        try {
            return Optional.of(objectMapper.readValue(bytes, PdfTranscript.class));
        } catch (IOException e) {
            throw new PdfProcessingException("PDF 텍스트 변환 캐시 역직렬화에 실패했습니다: " + key, e);
        }
    }

    @Override
    public void save(String memberId, String contentId, String profile, PdfTranscript transcript) {
        String key = KEY_FORMAT.formatted(memberId, contentId, profile);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(transcript);
        } catch (IOException e) {
            throw new PdfProcessingException("PDF 텍스트 변환 결과 직렬화에 실패했습니다", e);
        }
        try {
            s3Client.putObject(
                    PutObjectRequest.builder().bucket(bucket).key(key).contentType("application/json")
                            .tagging(TTL_TAG).build(),
                    RequestBody.fromBytes(bytes));
        } catch (Exception e) {
            throw new PdfProcessingException("PDF 텍스트 변환 결과 S3 저장에 실패했습니다: " + key, e);
        }
    }
}
