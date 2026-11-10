package kr.moondeuk.api.support;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import kr.moondeuk.api.content.infrastructure.S3.S3ObjectCopier;

// 실 S3 CopyObject 금지 — 대상 키 → 원본 URL 을 기록하고 FakeS3ContentWriter 와 같은 URL 형식으로 돌려준다.
// 원본이 FakeS3ContentWriter 로 쓴 객체면 바이트도 대상 키로 복사해 "복사본이 읽힌다"를 흉내 낸다.
public class FakeS3ObjectCopier implements S3ObjectCopier {

    private static final String URL_PREFIX = "https://test-bucket.s3.us-east-1.amazonaws.com/";

    private final FakeS3ContentWriter writer;
    public final Map<String, String> copies = new ConcurrentHashMap<>();

    public FakeS3ObjectCopier(FakeS3ContentWriter writer) {
        this.writer = writer;
    }

    @Override
    public String copy(String sourceUrl, String targetKey) {
        copies.put(targetKey, sourceUrl);
        byte[] bytes = writer.written(sourceUrl);
        if (bytes != null) {
            writer.binaryObjects.put(targetKey, bytes);
        }
        return URL_PREFIX + targetKey;
    }
}
