package kr.moondeuk.api.review.generation.infrastructure.S3;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Uri;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

// S3 객체 URL(https://<bucket>.s3.<region>.amazonaws.com/<key>) → GET 서명 URL. 서명은 호출 직전(LLM 퍼밋을 쥔 뒤)에 하므로
// 리미터 대기 시간과 무관하고, ttl 은 한 호출의 재시도(429 백오프·읽기 타임아웃)까지만 덮으면 된다.
// 만료된 URL 이면 OpenAI 가 400 "Error while downloading file. Upstream status code: 403." 으로 거절한다(2026-11-05 실측).
// 서명 주체는 태스크 역할 — 이미 슬라이스를 GetObject 로 내려받던 권한 그대로다(버킷 정책 없음, 퍼블릭 차단은 서명 요청과 무관).
@Slf4j
@Component
public class PresignedS3DocumentUrlSigner implements S3DocumentUrlSigner {

    // SigV4 서명 URL 상한
    static final Duration MAX_TTL = Duration.ofDays(7);

    private final S3Client s3Client;
    private final S3Presigner presigner;
    private final boolean enabled;
    private final Duration ttl;

    public PresignedS3DocumentUrlSigner(S3Client s3Client, S3Presigner presigner,
                                        @Value("${app.ai.openai.document-url.enabled}") boolean enabled,
                                        @Value("${app.ai.openai.document-url.ttl}") Duration ttl) {
        if (ttl == null || ttl.isNegative() || ttl.isZero() || ttl.compareTo(MAX_TTL) > 0) {
            throw new IllegalArgumentException("app.ai.openai.document-url.ttl 은 0 초과 7일 이하여야 합니다: " + ttl);
        }
        this.s3Client = s3Client;
        this.presigner = presigner;
        this.enabled = enabled;
        this.ttl = ttl;
    }

    @Override
    public Optional<String> presignGet(String s3Url) {
        if (!enabled) {
            return Optional.empty();
        }
        S3Uri uri;
        try {
            uri = s3Client.utilities().parseUri(URI.create(s3Url));
        } catch (RuntimeException e) {
            log.warn("S3 URL 이 아니라 서명하지 않고 바이트로 싣는다 [url={}]", s3Url);
            return Optional.empty();
        }
        if (uri.bucket().isEmpty() || uri.key().isEmpty()) {
            log.warn("버킷·키가 없는 URL 이라 서명하지 않고 바이트로 싣는다 [url={}]", s3Url);
            return Optional.empty();
        }
        GetObjectPresignRequest request = GetObjectPresignRequest.builder()
                .signatureDuration(ttl)
                .getObjectRequest(get -> get.bucket(uri.bucket().get()).key(uri.key().get()))
                .build();
        return Optional.of(presigner.presignGetObject(request).url().toString());
    }
}
