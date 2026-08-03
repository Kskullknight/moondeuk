package kr.moondeuk.api.content.domain;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// 소스 업로드 크기 제한(DEV-261): 파일 업로드(presign·complete)와 노션 업로드가 같은 기준값을 쓴다.
// 기준값은 설정으로만 주입한다 — 0 이하로 잘못 주입되면 전 업로드가 거부되므로 부팅 시점에 실패시킨다.
@Component
public class UploadLimitPolicy {

    private final long maxSourceSizeBytes;

    public UploadLimitPolicy(@Value("${app.content.upload.max-source-size-bytes}") long maxSourceSizeBytes) {
        if (maxSourceSizeBytes <= 0) {
            throw new IllegalArgumentException("app.content.upload.max-source-size-bytes는 1 이상이어야 합니다: " + maxSourceSizeBytes);
        }
        this.maxSourceSizeBytes = maxSourceSizeBytes;
    }

    public long getMaxSourceSizeBytes() {
        return maxSourceSizeBytes;
    }

    public boolean exceedsSourceSize(long actualBytes) {
        return actualBytes > maxSourceSizeBytes;
    }
}
