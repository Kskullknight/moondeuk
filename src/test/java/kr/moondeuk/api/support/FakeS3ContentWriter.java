package kr.moondeuk.api.support;

import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;

public class FakeS3ContentWriter implements S3ContentWriter {

    @Override
    public String upload(String key, String content, String contentType) {
        return "https://test-bucket.s3.us-east-1.amazonaws.com/" + key;
    }
}
