package kr.moondeuk.api.support;

import kr.moondeuk.api.content.infrastructure.S3.S3ObjectReader;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// content 도메인의 S3 키 읽기 fake — 등록한 키의 바이트만 돌려주고, 없으면 실 구현처럼 예외를 던진다.
public class FakeS3ObjectReader implements S3ObjectReader {

    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    public volatile String lastKey;

    public void register(String key, byte[] bytes) {
        objects.put(key, bytes);
    }

    @Override
    public byte[] read(String key) {
        lastKey = key;
        byte[] bytes = objects.get(key);
        if (bytes == null) {
            throw new IllegalStateException("등록되지 않은 S3 키: " + key);
        }
        return bytes;
    }

    public void reset() {
        objects.clear();
        lastKey = null;
    }
}
