package kr.moondeuk.api.support;

import kr.moondeuk.api.content.exception.FileNotUploadedException;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;

import java.time.Duration;

public class FakeS3UploadUrlIssuer implements S3UploadUrlIssuer {

    public volatile boolean objectPresent = true;

    @Override
    public String presignPut(String key, String contentType, Duration expiry) {
        return "https://test-bucket.s3.us-east-1.amazonaws.com/" + key + "?sig=fake";
    }

    @Override
    public UploadedObject verifyUploaded(String key) {
        if (!objectPresent) {
            throw new FileNotUploadedException(key);
        }
        return new UploadedObject(1024L, "https://test-bucket.s3.us-east-1.amazonaws.com/" + key);
    }
}
