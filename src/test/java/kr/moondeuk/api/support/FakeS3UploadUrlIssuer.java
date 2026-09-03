package kr.moondeuk.api.support;

import kr.moondeuk.api.content.exception.FileNotUploadedException;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

// 프리사인드 업로드 fake. 두 가지 방식으로 "올라온 객체"를 흉내 낸다:
//  - 전역 기본값(objectPresent·uploadedSize): 키를 모르는 통합 테스트용 — 모든 verify에 적용
//  - 키별 등록(markUploaded): 단위 테스트용 — 전역 기본값보다 우선
public class FakeS3UploadUrlIssuer implements S3UploadUrlIssuer {

    public volatile boolean objectPresent = true;
    public volatile long uploadedSize = 1024L;
    public volatile boolean deleteFailure;

    public volatile String lastKey;
    public volatile String lastPresignedUrl;
    public volatile Long lastContentLength;
    public volatile String lastVerifiedKey;
    public final List<String> deletedKeys = new CopyOnWriteArrayList<>();

    private final Map<String, Long> uploadedByKey = new ConcurrentHashMap<>();

    public void markUploaded(String key, long size) {
        uploadedByKey.put(key, size);
    }

    @Override
    public String presignPut(String key, String contentType, long contentLength, Duration expiry) {
        lastKey = key;
        lastContentLength = contentLength;
        lastPresignedUrl = "https://test-bucket.s3.us-east-1.amazonaws.com/" + key + "?sig=fake";
        return lastPresignedUrl;
    }

    @Override
    public UploadedObject verifyUploaded(String key) {
        lastVerifiedKey = key;
        Long size = uploadedByKey.get(key);
        if (size == null) {
            if (!objectPresent) {
                throw new FileNotUploadedException(key);
            }
            size = uploadedSize;
        }
        return new UploadedObject(size, "https://test-bucket.s3.us-east-1.amazonaws.com/" + key);
    }

    @Override
    public void deleteUploaded(String key) {
        if (deleteFailure) {
            throw new RuntimeException("delete failed");
        }
        deletedKeys.add(key);
    }

    public void reset() {
        objectPresent = true;
        uploadedSize = 1024L;
        deleteFailure = false;
        lastKey = null;
        lastPresignedUrl = null;
        lastContentLength = null;
        lastVerifiedKey = null;
        deletedKeys.clear();
        uploadedByKey.clear();
    }
}
