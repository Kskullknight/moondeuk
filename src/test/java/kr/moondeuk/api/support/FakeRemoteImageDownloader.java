package kr.moondeuk.api.support;

import kr.moondeuk.api.content.infrastructure.notion.RemoteImageDownloader;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// URL별 미리 등록한 이미지를 돌려준다. 등록되지 않은 URL은 다운로드 실패로 취급한다.
public class FakeRemoteImageDownloader implements RemoteImageDownloader {

    private final Map<String, DownloadedImage> responses = new ConcurrentHashMap<>();

    public void serve(String url, byte[] bytes, String contentType) {
        responses.put(url, new DownloadedImage(bytes, contentType, url));
    }

    public void reset() {
        responses.clear();
    }

    @Override
    public DownloadedImage download(String url) {
        DownloadedImage image = responses.get(url);
        if (image == null) {
            throw new IllegalStateException("등록되지 않은 이미지 URL: " + url);
        }
        return image;
    }
}
