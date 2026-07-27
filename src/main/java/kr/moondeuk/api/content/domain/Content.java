package kr.moondeuk.api.content.domain;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

// S3에 저장된 콘텐츠(노션 페이지 마크다운·업로드 파일 공통)를 추적하는 도메인 객체. file 테이블에 매핑된다.
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Content {

    private String id;
    private String memberId;
    private String name;
    private FileType fileType;
    private long fileSize;
    private String url;
    private Instant createdAt;
    // 노션 유래 콘텐츠만 값이 있고 파일 직접 업로드는 null — (memberId, notionPageId)로 재업로드를 식별한다
    private String notionPageId;

    public static String generateKey(String memberId, FileSource fileSource,
                                     String pageTitle, FileType fileType) {

        return String.join("/",
                memberId,
                fileSource.directory(),
                pageTitle + "." + fileType.extension());
    }


    public static Content create(String contentId, String memberId, String name, FileType fileType, long fileSize, String url) {
        Content content = new Content();
        content.id = contentId;
        content.memberId = memberId;
        content.name = name;
        content.fileType = fileType;
        content.fileSize = fileSize;
        content.url = url;
        content.createdAt = Instant.now();
        return content;
    }

    public static Content createFromNotion(String contentId, String memberId, String name, FileType fileType,
                                           long fileSize, String url, String notionPageId) {
        Content content = create(contentId, memberId, name, fileType, fileSize, url);
        content.notionPageId = notionPageId;
        return content;
    }

    // 재업로드 시 내용 관련 값만 갱신한다 — name·createdAt은 최초 값을 유지한다
    public void refreshContent(long fileSize, String url) {
        this.fileSize = fileSize;
        this.url = url;
    }

    public static Content reconstitute(String id, String memberId, String name, FileType fileType,
                                       long fileSize, String url, Instant createdAt, String notionPageId) {
        Content content = new Content();
        content.id = id;
        content.memberId = memberId;
        content.name = name;
        content.fileType = fileType;
        content.fileSize = fileSize;
        content.url = url;
        content.createdAt = createdAt;
        content.notionPageId = notionPageId;
        return content;
    }

    public boolean isOwnedBy(String memberId) {
        return this.memberId.equals(memberId);
    }

    public boolean isFromNotion() {
        return notionPageId != null;
    }
}
