package kr.moondeuk.api.content.infrastructure.S3;

import kr.moondeuk.api.content.exception.FileNotUploadedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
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
}
