package kr.moondeuk.api.content.infrastructure.notion;

// 노션 서명 URL에서 이미지 바이트를 수집한다.
// finalUrl: 리다이렉트를 따라간 뒤의 최종 URL — 호출부가 최종 호스트를 재검증(SSRF 방지)하는 데 쓴다.
public interface RemoteImageDownloader {

    DownloadedImage download(String url);

    record DownloadedImage(byte[] bytes, String contentType, String finalUrl) {
    }
}
