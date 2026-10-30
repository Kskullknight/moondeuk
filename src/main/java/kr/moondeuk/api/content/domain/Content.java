package kr.moondeuk.api.content.domain;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.text.Normalizer;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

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
    // 퀴즈 생성 요청 때 잰 LLM 입력 토큰 수(system 프롬프트 + 문서 + 이미지, 상한 판정 값) — 아직 안 쟀거나 내용이 바뀌었으면 null
    private Integer llmInputTokens;

    public static String generateKey(String memberId, FileSource fileSource,
                                     String pageTitle, FileType fileType) {

        return String.join("/",
                "member",
                memberId,
                fileSource.directory(),
                sanitizeName(pageTitle) + "." + fileType.extension());
    }

    // 경로 구분자·URL 예약문자·제어문자가 key 계층이나 프리사인 URL을 오염시키지 못하도록,
    // 문자·숫자·공백·(-_.()) 외에는 전부 _로 치환한다
    private static final Pattern UNSAFE_NAME_CHARS = Pattern.compile("[^\\p{L}\\p{N} \\-_.()]");

    private static String sanitizeName(String name) {
        String sanitized = UNSAFE_NAME_CHARS.matcher(toNfc(name)).replaceAll("_").strip();
        return sanitized.isEmpty() ? "untitled" : sanitized;
    }

    // macOS 파일명은 자모 분리형(NFD)으로 올라와 완성형(NFC) 검색어와 바이트가 달라 LIKE·equals 에 걸리지 않는다(DEV-674).
    // 보이는 글자는 같으므로 저장·key 는 NFC 로 고정한다.
    public static String toNfc(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFC);
    }


    // 업로드 파일명은 신뢰할 수 없는 입력이라 정제해 저장한다
    public static Content create(String contentId, String memberId, String name, FileType fileType, long fileSize, String url) {
        return newContent(contentId, memberId, sanitizeName(name), fileType, fileSize, url);
    }

    // 노션 제목은 key에 쓰이지 않으므로(페이지 ID 사용) 표시용 원본을 그대로 보존한다 (DEV-293 결정 유지).
    // 정규형만 NFC 로 맞춘다 — 보이는 글자는 바뀌지 않는다.
    public static Content createFromNotion(String contentId, String memberId, String name, FileType fileType,
                                           long fileSize, String url, String notionPageId) {
        Content content = newContent(contentId, memberId, toNfc(name), fileType, fileSize, url);
        content.notionPageId = notionPageId;
        return content;
    }

    private static Content newContent(String contentId, String memberId, String name,
                                      FileType fileType, long fileSize, String url) {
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

    // 재업로드 시 내용 관련 값만 갱신한다 — name·createdAt은 최초 값을 유지한다.
    // 토큰 수는 이전 내용으로 잰 값이라 비운다 — 다음 생성 요청 때 다시 잰다.
    public void refreshContent(long fileSize, String url) {
        this.fileSize = fileSize;
        this.url = url;
        this.llmInputTokens = null;
    }

    public static Content reconstitute(String id, String memberId, String name, FileType fileType,
                                       long fileSize, String url, Instant createdAt, String notionPageId) {
        return reconstitute(id, memberId, name, fileType, fileSize, url, createdAt, notionPageId, null);
    }

    public static Content reconstitute(String id, String memberId, String name, FileType fileType,
                                       long fileSize, String url, Instant createdAt, String notionPageId,
                                       Integer llmInputTokens) {
        Content content = new Content();
        content.id = id;
        content.memberId = memberId;
        content.name = name;
        content.fileType = fileType;
        content.fileSize = fileSize;
        content.url = url;
        content.createdAt = createdAt;
        content.notionPageId = notionPageId;
        content.llmInputTokens = llmInputTokens;
        return content;
    }

    public boolean isOwnedBy(String memberId) {
        return this.memberId.equals(memberId);
    }

    public boolean isFromNotion() {
        return notionPageId != null;
    }
}
