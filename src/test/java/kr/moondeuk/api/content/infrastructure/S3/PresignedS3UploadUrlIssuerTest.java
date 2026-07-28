package kr.moondeuk.api.content.infrastructure.S3;

import kr.moondeuk.api.content.exception.FileNotUploadedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PresignedS3UploadUrlIssuerTest {

    S3Client s3Client;
    S3Presigner presigner;
    PresignedS3UploadUrlIssuer sut;

    @BeforeEach
    void setUp() {
        s3Client = mock(S3Client.class);
        presigner = mock(S3Presigner.class);
        sut = new PresignedS3UploadUrlIssuer(presigner, s3Client, "test-bucket");
    }

    @Nested
    class verifyUploaded_예외_처리 {

        @Test
        void headObject가_404_NoSuchKey면_FileNotUploadedException을_던진다() {
            // given
            String key = "files/missing-404.pdf";
            S3Exception notFound = (S3Exception) S3Exception.builder()
                    .statusCode(404)
                    .message("Not Found")
                    .build();
            when(s3Client.headObject(any(HeadObjectRequest.class))).thenThrow(notFound);

            // when & then
            assertThatThrownBy(() -> sut.verifyUploaded(key))
                    .isInstanceOf(FileNotUploadedException.class);
        }

        @Test
        void headObject가_403_Forbidden이면_FileNotUploadedException을_던진다() {
            // given: ListBucket 권한이 없으면 미존재 객체도 403으로 온다 (회귀 방지 대상)
            String key = "files/missing-403.pdf";
            S3Exception forbidden = (S3Exception) S3Exception.builder()
                    .statusCode(403)
                    .message("Forbidden")
                    .build();
            when(s3Client.headObject(any(HeadObjectRequest.class))).thenThrow(forbidden);

            // when & then
            assertThatThrownBy(() -> sut.verifyUploaded(key))
                    .isInstanceOf(FileNotUploadedException.class);
        }

        @Test
        void headObject가_그_외_상태코드면_S3Exception을_그대로_던진다() {
            // given
            String key = "files/server-error.pdf";
            S3Exception serverError = (S3Exception) S3Exception.builder()
                    .statusCode(500)
                    .message("Internal Server Error")
                    .build();
            when(s3Client.headObject(any(HeadObjectRequest.class))).thenThrow(serverError);

            // when & then
            assertThatThrownBy(() -> sut.verifyUploaded(key))
                    .isInstanceOf(S3Exception.class)
                    .isNotInstanceOf(FileNotUploadedException.class);
        }
    }

    @Nested
    class presignPut_크기_바인딩 {

        @Test
        void presignPut은_contentLength를_서명_요청에_포함한다() {
            // given
            PresignedPutObjectRequest presigned = mock(PresignedPutObjectRequest.class);
            when(presigned.url()).thenReturn(url("https://test-bucket.s3.us-east-1.amazonaws.com/files/a.pdf?sig=x"));
            when(presigner.presignPutObject(any(PutObjectPresignRequest.class))).thenReturn(presigned);

            // when
            sut.presignPut("files/a.pdf", "application/pdf", 2048L, Duration.ofMinutes(5));

            // then
            ArgumentCaptor<PutObjectPresignRequest> captor = ArgumentCaptor.forClass(PutObjectPresignRequest.class);
            verify(presigner).presignPutObject(captor.capture());
            assertThat(captor.getValue().putObjectRequest().contentLength()).isEqualTo(2048L);
        }

        @Test
        void 실제_서명_URL의_SignedHeaders에_content_length가_포함된다() {
            // given: 실물 presigner로 서명해 Content-Length가 서명 대상 헤더인지 증명한다(우회 불가 보장)
            try (S3Presigner realPresigner = S3Presigner.builder()
                    .region(Region.US_EAST_1)
                    .credentialsProvider(StaticCredentialsProvider.create(
                            AwsBasicCredentials.create("test-access-key", "test-secret-key")))
                    .build()) {
                PresignedS3UploadUrlIssuer realSut = new PresignedS3UploadUrlIssuer(realPresigner, s3Client, "test-bucket");

                // when
                String url = realSut.presignPut("files/a.pdf", "application/pdf", 2048L, Duration.ofMinutes(5));

                // then
                assertThat(url).contains("X-Amz-SignedHeaders=");
                assertThat(urlDecode(url)).contains("content-length");
            }
        }
    }

    @Nested
    class deleteUploaded_삭제 {

        @Test
        void deleteUploaded는_버킷과_키로_deleteObject를_호출한다() {
            // when
            sut.deleteUploaded("files/rejected.pdf");

            // then
            ArgumentCaptor<DeleteObjectRequest> captor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
            verify(s3Client).deleteObject(captor.capture());
            assertThat(captor.getValue().bucket()).isEqualTo("test-bucket");
            assertThat(captor.getValue().key()).isEqualTo("files/rejected.pdf");
        }
    }

    private static java.net.URL url(String value) {
        try {
            return java.net.URI.create(value).toURL();
        } catch (java.net.MalformedURLException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static String urlDecode(String value) {
        return java.net.URLDecoder.decode(value, java.nio.charset.StandardCharsets.UTF_8);
    }
}
