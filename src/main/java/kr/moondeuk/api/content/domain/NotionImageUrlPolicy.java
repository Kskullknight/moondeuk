package kr.moondeuk.api.content.domain;

import java.net.URI;
import java.util.regex.Pattern;

// 노션이 호스팅하는(=1시간 만료 서명 URL이라 이관해야 하는) 이미지 URL 판정.
// 그 외 호스트(사용자가 붙인 외부 링크)는 만료되지 않는 남의 URL이므로 이관 대상이 아니다.
// 문자열 와일드카드가 아니라 URI로 파싱해 host와 path를 분리 검증한다 —
// "https://evil.com/prod-files-secure.s3..." 같은 위장을 막는다.
public final class NotionImageUrlPolicy {

    // virtual-hosted 스타일 (실측 표본이 이 형태)
    private static final Pattern NOTION_S3_HOST =
            Pattern.compile("^prod-files-secure\\.s3\\.[a-z0-9-]+\\.amazonaws\\.com$");
    // path-style: host가 s3.<region>.amazonaws.com이고 첫 path segment가 secure.notion-static.com
    private static final Pattern S3_PATH_STYLE_HOST =
            Pattern.compile("^s3\\.[a-z0-9-]+\\.amazonaws\\.com$");

    private NotionImageUrlPolicy() {
    }

    public static boolean isNotionHosted(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            return false;
        }
        String host = uri.getHost().toLowerCase();

        if (NOTION_S3_HOST.matcher(host).matches()) {
            return true;
        }
        if (host.equals("notion-static.com") || host.endsWith(".notion-static.com")) {
            return true;
        }
        if (host.equals("notion.so") || host.endsWith(".notion.so")) {
            return true;
        }
        if (S3_PATH_STYLE_HOST.matcher(host).matches()) {
            String path = uri.getPath();
            return path != null && (path.startsWith("/secure.notion-static.com/"));
        }
        return false;
    }
}
