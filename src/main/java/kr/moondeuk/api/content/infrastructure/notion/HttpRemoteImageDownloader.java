package kr.moondeuk.api.content.infrastructure.notion;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

// JDK HttpClient 기반 구현. 429 재시도 같은 것을 직접 만들지 않는다 — 먼저 실측하라(PR 1 교훈).
@Component
public class HttpRemoteImageDownloader implements RemoteImageDownloader {

    // 응답 바이트 상한: Content-Length를 믿지 않고 스트리밍 중 세다가 초과하면 중단한다.
    // 규격 초과 이미지는 ImageFitter가 축소해 살리므로 상한은 "정상 이미지가 걸릴 일 없는" 크기로 넉넉히 둔다.
    private static final long DEFAULT_MAX_BYTES = 52_428_800L; // 50MB
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(30);
    private static final int BUFFER_SIZE = 8192;

    private final HttpClient httpClient;
    private final long maxBytes;

    public HttpRemoteImageDownloader() {
        this(DEFAULT_MAX_BYTES);
    }

    HttpRemoteImageDownloader(long maxBytes) {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.maxBytes = maxBytes;
    }

    @Override
    public DownloadedImage download(String url) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(RESPONSE_TIMEOUT)
                .GET()
                .build();
        try {
            HttpResponse<InputStream> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() != 200) {
                    throw new IllegalStateException(
                            "이미지 다운로드 실패: status=" + response.statusCode() + ", url=" + url);
                }
                byte[] bytes = readCapped(body, url);
                String contentType = response.headers().firstValue("Content-Type").orElse(null);
                return new DownloadedImage(bytes, contentType, response.uri().toString());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("이미지 다운로드 실패: url=" + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("이미지 다운로드 중단: url=" + url, e);
        }
    }

    private byte[] readCapped(InputStream body, String url) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[BUFFER_SIZE];
        int read;
        while ((read = body.read(buffer)) != -1) {
            if (out.size() + read > maxBytes) {
                throw new IllegalStateException("이미지 응답이 상한을 초과했습니다: limit=" + maxBytes + ", url=" + url);
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}
