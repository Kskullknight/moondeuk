package kr.moondeuk.api.content.exception;

// 노션 이미지를 우리 저장소로 옮기지 못함.
// 원본 서명 URL을 남기고 성공을 반환하면 1시간 뒤 깨질 문서를 정상으로 저장하게 되므로 업로드 전체를 실패시킨다.
// reason: download_failed / upload_failed / timeout — API 응답과 PostHog에 동일 문자열로 나간다.
public class NotionImageRelocationException extends RuntimeException {

    public static final String REASON_DOWNLOAD_FAILED = "download_failed";
    public static final String REASON_UPLOAD_FAILED = "upload_failed";
    public static final String REASON_TIMEOUT = "timeout";

    private final String reason;
    private final int imageOrder;

    public NotionImageRelocationException(String reason, int imageOrder, Throwable cause) {
        super("노션 이미지 이관에 실패했습니다. reason=" + reason + ", imageOrder=" + imageOrder, cause);
        this.reason = reason;
        this.imageOrder = imageOrder;
    }

    public String getReason() {
        return reason;
    }

    public int getImageOrder() {
        return imageOrder;
    }
}
