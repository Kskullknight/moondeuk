package kr.moondeuk.api.review.generation.infrastructure.S3;

public interface S3ContentReader {
    public byte[] download(String url);
}
