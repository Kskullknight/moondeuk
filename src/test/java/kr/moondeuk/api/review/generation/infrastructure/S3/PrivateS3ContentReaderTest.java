package kr.moondeuk.api.review.generation.infrastructure.S3;

import kr.moondeuk.api.review.generation.exception.S3DownloadException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Utilities;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PrivateS3ContentReaderTest {

    private static final String DOCUMENT_URL = "https://bucket.s3.us-east-1.amazonaws.com/doc.pdf";

    private final S3Client s3Client = mock(S3Client.class);
    private final PrivateS3ContentReader reader = new PrivateS3ContentReader(s3Client);

    @BeforeEach
    void setUp() {
        when(s3Client.utilities()).thenReturn(S3Utilities.builder().region(Region.US_EAST_1).build());
    }

    @Test
    void S3_서비스_예외면_에러코드를_메시지에_담아_S3DownloadException으로_감싼다() {
        // given
        S3Exception aws = (S3Exception) S3Exception.builder()
                .statusCode(404)
                .awsErrorDetails(AwsErrorDetails.builder()
                        .errorCode("NoSuchKey")
                        .errorMessage("The specified key does not exist.")
                        .build())
                .build();
        when(s3Client.getObjectAsBytes(any(GetObjectRequest.class))).thenThrow(aws);

        // when & then
        assertThatThrownBy(() -> reader.download(DOCUMENT_URL))
                .isInstanceOf(S3DownloadException.class)
                .hasMessageContaining("NoSuchKey")
                .hasMessageContaining("404")
                .hasCause(aws);
    }

    @Test
    void 그_외_예외는_기존_고정_메시지로_감싼다() {
        // given
        RuntimeException failure = new RuntimeException("connection reset");
        when(s3Client.getObjectAsBytes(any(GetObjectRequest.class))).thenThrow(failure);

        // when & then
        assertThatThrownBy(() -> reader.download(DOCUMENT_URL))
                .isInstanceOf(S3DownloadException.class)
                .hasMessage("S3에서 콘텐츠를 다운로드하는 데 실패했습니다.")
                .hasCause(failure);
    }
}
