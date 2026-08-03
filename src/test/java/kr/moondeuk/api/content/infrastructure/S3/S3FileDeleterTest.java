package kr.moondeuk.api.content.infrastructure.S3;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class S3FileDeleterTest {

    private final S3Client s3Client = mock(S3Client.class);
    private final S3FileDeleter deleter = new S3FileDeleter(s3Client, "test-bucket");

    @Test
    void URL에서_키를_추출해_삭제한다() {
        deleter.deleteQuietly("https://test-bucket.s3.ap-northeast-2.amazonaws.com/contents/abc%20d.pdf");

        verify(s3Client).deleteObject(DeleteObjectRequest.builder()
                .bucket("test-bucket")
                .key("contents/abc d.pdf")
                .build());
    }

    @Test
    void 삭제_실패해도_예외를_던지지_않는다() {
        when(s3Client.deleteObject(any(DeleteObjectRequest.class)))
                .thenThrow(new RuntimeException("s3 down"));

        assertThatCode(() -> deleter.deleteQuietly(
                "https://test-bucket.s3.ap-northeast-2.amazonaws.com/contents/x.pdf"))
                .doesNotThrowAnyException();
    }
}
