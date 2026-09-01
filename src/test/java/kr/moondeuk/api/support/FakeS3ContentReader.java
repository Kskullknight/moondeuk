package kr.moondeuk.api.support;

import kr.moondeuk.api.review.generation.exception.S3DownloadException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// 실 S3 다운로드 금지 — URL별로 등록된 페이크 바이트를 돌려준다.
public class FakeS3ContentReader implements S3ContentReader {

    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();

    public void register(String url, byte[] bytes) {
        objects.put(url, bytes);
    }

    @Override
    public byte[] download(String url) {
        byte[] bytes = objects.get(url);
        if (bytes == null) {
            throw new S3DownloadException(new IllegalStateException("등록되지 않은 URL: " + url));
        }
        return bytes;
    }
}
