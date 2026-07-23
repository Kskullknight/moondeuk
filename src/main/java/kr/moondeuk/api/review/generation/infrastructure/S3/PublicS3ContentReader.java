package kr.moondeuk.api.review.generation.infrastructure.S3;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.exception.AiResponseException;
import kr.moondeuk.api.review.generation.exception.S3DownloadException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

@Component
public class PublicS3ContentReader implements S3ContentReader {
    private final HttpClient httpClient;

    public PublicS3ContentReader() {
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public byte[] download(String url) {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .GET()
                .build();

        try {
            HttpResponse<byte[]> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofByteArray()
            );

            if (response.statusCode() != 200) {
                throw new AiResponseException(response.statusCode());
            }
            return response.body();
        } catch (IOException e) {
            throw new S3DownloadException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new S3DownloadException(e);
        }
    }
}
