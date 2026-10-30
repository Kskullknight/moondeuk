package kr.moondeuk.api.support;

import kr.moondeuk.api.content.exception.S3UploadException;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

// 이미지 이관이 동시 4장 병렬로 업로드하므로 스레드 안전하게 기록한다.
public class FakeS3ContentWriter implements S3ContentWriter {

    public volatile String lastTextKey;
    public volatile String lastTextContent;
    // 텍스트(마크다운) 업로드 실패 주입 — 실제 PrivateS3ContentWriter와 같은 타입으로 던진다
    public volatile boolean failTextUpload;
    public final Map<String, byte[]> binaryObjects = new ConcurrentHashMap<>();
    // 텍스트 업로드도 키별로 남긴다 — FakeS3ContentReader 가 "쓴 객체는 읽힌다"를 흉내 낼 때 쓴다
    public final Map<String, String> textObjects = new ConcurrentHashMap<>();
    public volatile String lastBinaryContentType;
    public final List<String> deletedKeys = new CopyOnWriteArrayList<>();

    @Override
    public String upload(String key, String content, String contentType) {
        if (failTextUpload) {
            throw new S3UploadException(key, new RuntimeException("마크다운 업로드 실패 주입"));
        }
        lastTextKey = key;
        lastTextContent = content;
        textObjects.put(key, content);
        return urlOf(key);
    }

    @Override
    public String upload(String key, byte[] content, String contentType) {
        binaryObjects.put(key, content);
        lastBinaryContentType = contentType;
        return urlOf(key);
    }

    @Override
    public void delete(String key) {
        deletedKeys.add(key);
        binaryObjects.remove(key);
    }

    public void reset() {
        lastBinaryContentType = null;
        failTextUpload = false;
        lastTextKey = null;
        lastTextContent = null;
        binaryObjects.clear();
        textObjects.clear();
        deletedKeys.clear();
    }

    // 이 페이크로 쓴 객체를 URL로 찾는다 — 없으면 null
    public byte[] written(String url) {
        if (!url.startsWith(URL_PREFIX)) {
            return null;
        }
        String key = url.substring(URL_PREFIX.length());
        byte[] binary = binaryObjects.get(key);
        if (binary != null) {
            return binary;
        }
        String text = textObjects.get(key);
        return text == null ? null : text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static final String URL_PREFIX = "https://test-bucket.s3.us-east-1.amazonaws.com/";

    private static String urlOf(String key) {
        return URL_PREFIX + key;
    }
}
