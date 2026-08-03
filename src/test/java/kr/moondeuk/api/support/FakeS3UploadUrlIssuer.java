package kr.moondeuk.api.support;

import kr.moondeuk.api.content.exception.FileNotUploadedException;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class FakeS3UploadUrlIssuer implements S3UploadUrlIssuer {

    public volatile boolean objectPresent = true;
    public volatile long uploadedSize = 1024L;
    public final List<String> deletedKeys = new CopyOnWriteArrayList<>();

    @Override
    public String presignPut(String key, String contentType, long contentLength, Duration expiry) {
        return "https://test-bucket.s3.us-east-1.amazonaws.com/" + key + "?sig=fake";
    }

    @Override
    public UploadedObject verifyUploaded(String key) {
        if (!objectPresent) {
            throw new FileNotUploadedException(key);
        }
        return new UploadedObject(uploadedSize, "https://test-bucket.s3.us-east-1.amazonaws.com/" + key);
    }

    @Override
    public void deleteUploaded(String key) {
        deletedKeys.add(key);
    }

    public void reset() {
        objectPresent = true;
        uploadedSize = 1024L;
        deletedKeys.clear();
    }
}
