package kr.moondeuk.api.review.generation.infrastructure.S3;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// S3 객체 URL → GET 서명 URL. 서명은 로컬 계산이라 네트워크 없이 검증한다(고정 자격증명)
class PresignedS3DocumentUrlSignerTest {

    private static final StaticCredentialsProvider CREDENTIALS =
            StaticCredentialsProvider.create(AwsBasicCredentials.create("AKIATESTTESTTEST", "secret"));
    private static final String SLICE_URL =
            "https://example-prod-app-bucket.s3.ap-northeast-2.amazonaws.com/member/m1/chunkingfile/p1/slice-1.pdf";

    private final S3Client s3Client = S3Client.builder()
            .region(Region.AP_NORTHEAST_2).credentialsProvider(CREDENTIALS).build();
    private final S3Presigner presigner = S3Presigner.builder()
            .region(Region.AP_NORTHEAST_2).credentialsProvider(CREDENTIALS).build();

    @AfterEach
    void close() {
        s3Client.close();
        presigner.close();
    }

    private PresignedS3DocumentUrlSigner signer(boolean enabled, Duration ttl) {
        return new PresignedS3DocumentUrlSigner(s3Client, presigner, enabled, ttl);
    }

    @Test
    void S3_객체_URL을_같은_버킷과_키의_GET_서명_URL로_바꾸고_만료는_ttl이다() {
        Optional<String> signed = signer(true, Duration.ofMinutes(30)).presignGet(SLICE_URL);

        assertThat(signed).isPresent();
        URI uri = URI.create(signed.get());
        assertThat(uri.getHost()).isEqualTo("example-prod-app-bucket.s3.ap-northeast-2.amazonaws.com");
        assertThat(uri.getPath()).isEqualTo("/member/m1/chunkingfile/p1/slice-1.pdf");
        assertThat(uri.getQuery()).contains("X-Amz-Expires=1800").contains("X-Amz-Signature=");
    }

    @Test
    void 키의_인코딩된_글자는_한_번만_인코딩된_채로_서명된다() {
        Optional<String> signed = signer(true, Duration.ofMinutes(30))
                .presignGet("https://example-prod-app-bucket.s3.ap-northeast-2.amazonaws.com/member/m1/doc%20a.pdf");

        assertThat(signed).isPresent();
        assertThat(URI.create(signed.get()).getRawPath()).isEqualTo("/member/m1/doc%20a.pdf");
    }

    @Test
    void 꺼져_있으면_빈_값이라_호출측이_바이트로_싣는다() {
        assertThat(signer(false, Duration.ofMinutes(30)).presignGet(SLICE_URL)).isEmpty();
    }

    @Test
    void S3_객체_URL이_아니면_빈_값이다() {
        PresignedS3DocumentUrlSigner signer = signer(true, Duration.ofMinutes(30));

        assertThat(signer.presignGet("http://localhost:8080/files/a.pdf")).isEmpty();
        assertThat(signer.presignGet("https://example-prod-app-bucket.s3.ap-northeast-2.amazonaws.com/")).isEmpty();
    }

    @Test
    void ttl은_0_초과_7일_이하만_허용한다() {
        assertThatThrownBy(() -> signer(true, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> signer(true, Duration.ofDays(8))).isInstanceOf(IllegalArgumentException.class);
    }
}
