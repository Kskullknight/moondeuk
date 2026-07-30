package kr.moondeuk.api.content.infrastructure.notion;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpRemoteImageDownloaderTest {

    HttpServer server;
    String baseUrl;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Nested
    class 다운로드 {

        @Test
        void 바이트와_content_type과_최종_URL을_돌려준다() {
            // given
            byte[] image = {1, 2, 3, 4, 5};
            server.createContext("/img.png", exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "image/png");
                exchange.sendResponseHeaders(200, image.length);
                exchange.getResponseBody().write(image);
                exchange.close();
            });
            HttpRemoteImageDownloader downloader = new HttpRemoteImageDownloader();

            // when
            RemoteImageDownloader.DownloadedImage downloaded = downloader.download(baseUrl + "/img.png");

            // then
            assertThat(downloaded.bytes()).isEqualTo(image);
            assertThat(downloaded.contentType()).isEqualTo("image/png");
            assertThat(downloaded.finalUrl()).isEqualTo(baseUrl + "/img.png");
        }

        @Test
        void 리다이렉트를_따라가고_최종_URL을_보고한다() {
            // given — 호출부의 최종 호스트 재검증(SSRF 방지)에 쓰이므로 finalUrl이 정확해야 한다
            byte[] image = {9, 8, 7};
            server.createContext("/moved", exchange -> {
                exchange.getResponseHeaders().add("Location", baseUrl + "/final.png");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
            server.createContext("/final.png", exchange -> {
                exchange.sendResponseHeaders(200, image.length);
                exchange.getResponseBody().write(image);
                exchange.close();
            });
            HttpRemoteImageDownloader downloader = new HttpRemoteImageDownloader();

            // when
            RemoteImageDownloader.DownloadedImage downloaded = downloader.download(baseUrl + "/moved");

            // then
            assertThat(downloaded.bytes()).isEqualTo(image);
            assertThat(downloaded.finalUrl()).isEqualTo(baseUrl + "/final.png");
        }

        @Test
        void 응답이_상한을_넘으면_스트리밍_중에_중단한다() {
            // given — Content-Length는 믿지 않는다: 실제 받은 바이트를 세다가 초과 시 끊는다
            byte[] big = new byte[10_000];
            server.createContext("/big.png", exchange -> {
                exchange.sendResponseHeaders(200, big.length);
                exchange.getResponseBody().write(big);
                exchange.close();
            });
            HttpRemoteImageDownloader downloader = new HttpRemoteImageDownloader(1_000L);

            // when & then
            assertThatThrownBy(() -> downloader.download(baseUrl + "/big.png"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("상한");
        }

        @Test
        void 상태_코드가_200이_아니면_예외를_던진다() {
            // given
            server.createContext("/gone.png", exchange -> {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
            });
            HttpRemoteImageDownloader downloader = new HttpRemoteImageDownloader();

            // when & then
            assertThatThrownBy(() -> downloader.download(baseUrl + "/gone.png"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("404");
        }
    }
}
