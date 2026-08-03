package kr.moondeuk.api.content.infrastructure.notion;

import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.content.domain.NotionImageUrlPolicy;
import kr.moondeuk.api.content.exception.NotionImageRelocationException;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.image.FittedImage;
import kr.moondeuk.api.content.infrastructure.image.ImageFitter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

// 노션 페이지 본문의 노션 호스팅 이미지를 우리 S3로 옮기고 본문 URL을 치환한다.
// 노션 이미지 URL은 1시간 만료 서명 URL — 옮기지 않고 저장하면 곧 깨질 문서를 정상으로 저장하는 셈이다.
// 실패는 업로드 전체 실패(NotionImageRelocationException). 규격 위반(픽셀·용량)은 실패가 아니라 ImageFitter가 축소로 흡수한다.
@Component
public class NotionImageRelocator {

    private static final int CONCURRENCY = 4;
    private static final Duration DEFAULT_BUDGET = Duration.ofSeconds(60);

    private final RemoteImageDownloader downloader;
    private final ImageFitter imageFitter;
    private final S3ContentWriter s3ContentWriter;
    private final ImageDeliveryLimits limits;
    private final Duration budget;

    @Autowired
    public NotionImageRelocator(RemoteImageDownloader downloader, ImageFitter imageFitter,
                                S3ContentWriter s3ContentWriter, ImageDeliveryLimits limits) {
        this(downloader, imageFitter, s3ContentWriter, limits, DEFAULT_BUDGET);
    }

    // 테스트에서 예산을 줄여 타임아웃 경로를 검증할 수 있도록 분리한 생성자
    NotionImageRelocator(RemoteImageDownloader downloader, ImageFitter imageFitter,
                         S3ContentWriter s3ContentWriter, ImageDeliveryLimits limits, Duration budget) {
        this.downloader = downloader;
        this.imageFitter = imageFitter;
        this.s3ContentWriter = s3ContentWriter;
        this.limits = limits;
        this.budget = budget;
    }

    // 규격에 맞춰 옮겨진 본문과 이미지 목록. 이미지의 fileId는 아직 없다 — 영속화 시점(NotionUploadRecorder)에 붙는다.
    public record RelocatedMarkdown(String markdown, List<RelocatedImage> images) {
    }

    public record RelocatedImage(int order, String objectKey, String url, ImageType type, long size,
                                 boolean downscaled) {
    }

    public RelocatedMarkdown relocate(String memberId, String notionPageId, String markdown) {
        List<ImageLink> notionLinks = parseImageLinks(markdown).stream()
                .filter(link -> NotionImageUrlPolicy.isNotionHosted(link.url()))
                .toList();
        if (notionLinks.isEmpty()) {
            return new RelocatedMarkdown(markdown, List.of());
        }

        List<RelocatedImage> images = relocateAll(memberId, notionPageId, notionLinks);
        return new RelocatedMarkdown(replaceUrls(markdown, notionLinks, images), images);
    }

    // 동시 4장 병렬, 전체 예산(기본 60초) 초과 시 중단하고 실패
    private List<RelocatedImage> relocateAll(String memberId, String notionPageId, List<ImageLink> links) {
        ExecutorService executor = Executors.newFixedThreadPool(Math.min(CONCURRENCY, links.size()));
        try {
            long deadlineNanos = System.nanoTime() + budget.toNanos();
            List<Future<RelocatedImage>> futures = new ArrayList<>();
            for (int order = 0; order < links.size(); order++) {
                final int imageOrder = order;
                final String url = links.get(order).url();
                futures.add(executor.submit(() -> relocateOne(memberId, notionPageId, imageOrder, url)));
            }

            List<RelocatedImage> images = new ArrayList<>();
            for (int order = 0; order < futures.size(); order++) {
                images.add(await(futures.get(order), order, deadlineNanos));
            }
            return images;
        } finally {
            executor.shutdownNow();
        }
    }

    private RelocatedImage await(Future<RelocatedImage> future, int order, long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        try {
            if (remaining <= 0) {
                throw new TimeoutException();
            }
            return future.get(remaining, TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            throw new NotionImageRelocationException(NotionImageRelocationException.REASON_TIMEOUT, order, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new NotionImageRelocationException(NotionImageRelocationException.REASON_TIMEOUT, order, e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof NotionImageRelocationException relocationFailure) {
                throw relocationFailure;
            }
            throw new NotionImageRelocationException(
                    NotionImageRelocationException.REASON_DOWNLOAD_FAILED, order, e.getCause());
        }
    }

    private RelocatedImage relocateOne(String memberId, String notionPageId, int order, String url) {
        RemoteImageDownloader.DownloadedImage downloaded;
        try {
            downloaded = downloader.download(url);
        } catch (RuntimeException e) {
            throw new NotionImageRelocationException(NotionImageRelocationException.REASON_DOWNLOAD_FAILED, order, e);
        }
        // 리다이렉트가 노션 밖으로 이탈했다면 그 응답은 노션 이미지가 아니다(SSRF 방지)
        if (!NotionImageUrlPolicy.isNotionHosted(downloaded.finalUrl())) {
            throw new NotionImageRelocationException(NotionImageRelocationException.REASON_DOWNLOAD_FAILED, order,
                    new IllegalStateException("리다이렉트 최종 호스트가 노션 호스팅이 아닙니다: " + downloaded.finalUrl()));
        }

        // 형식 판정은 magic bytes 우선 — 확장자가 없거나 실제 바이트와 다른 이미지가 실제로 있다
        ImageType type = ImageType.fromMagicBytes(downloaded.bytes());
        FittedImage fitted = imageFitter.fit(downloaded.bytes(), type, limits);

        // 결정적 키 — 재업로드가 곧 덮어쓰기 (Content.generateKey와 같은 원리)
        String key = String.join("/", "member", memberId, "notion-image", notionPageId,
                order + "." + fitted.type().extension());
        try {
            String s3Url = s3ContentWriter.upload(key, fitted.bytes(), contentTypeOf(fitted.type(), downloaded.contentType()));
            return new RelocatedImage(order, key, s3Url, fitted.type(), fitted.bytes().length,
                    fitted.downscaled());
        } catch (RuntimeException e) {
            throw new NotionImageRelocationException(NotionImageRelocationException.REASON_UPLOAD_FAILED, order, e);
        }
    }

    private static String contentTypeOf(ImageType type, String downloadedContentType) {
        return switch (type) {
            case PNG -> "image/png";
            case JPEG -> "image/jpeg";
            case GIF -> "image/gif";
            case WEBP -> "image/webp";
            case OTHER -> downloadedContentType != null && !downloadedContentType.isBlank()
                    ? downloadedContentType : "application/octet-stream";
        };
    }

    private static String replaceUrls(String markdown, List<ImageLink> links, List<RelocatedImage> images) {
        StringBuilder replaced = new StringBuilder(markdown.length());
        int position = 0;
        for (int order = 0; order < links.size(); order++) {
            ImageLink link = links.get(order);
            replaced.append(markdown, position, link.urlStart()).append(images.get(order).url());
            position = link.urlEnd();
        }
        replaced.append(markdown, position, markdown.length());
        return replaced.toString();
    }

    // ── Enhanced Markdown 이미지 링크 파싱 ─────────────────────────────────
    // ![Caption](URL) 뒤에 {color="..."} 같은 선택적 속성이 붙고 캡션에 이스케이프(\{, \$ 등)가 들어간다.
    // 단순 정규식은 깨진다 — 이스케이프를 인식하며 ]까지 스캔 → ( 확인 → 괄호 균형을 세며 )까지 스캔한다.
    // 뒤따르는 {...} 속성은 건드리지 않고 URL 구간만 치환 대상으로 삼는다.

    record ImageLink(int urlStart, int urlEnd, String url) {
    }

    static List<ImageLink> parseImageLinks(String markdown) {
        List<ImageLink> links = new ArrayList<>();
        int index = 0;
        while ((index = markdown.indexOf("![", index)) >= 0) {
            int captionEnd = scanEscaped(markdown, index + 2, ']');
            if (captionEnd < 0) {
                break;
            }
            if (captionEnd + 1 >= markdown.length() || markdown.charAt(captionEnd + 1) != '(') {
                index = captionEnd + 1;
                continue;
            }
            int destinationStart = captionEnd + 2;
            int destinationEnd = scanBalancedParens(markdown, destinationStart);
            if (destinationEnd < 0) {
                index = destinationStart;
                continue;
            }
            String destination = markdown.substring(destinationStart, destinationEnd);
            // (url "title") 형태면 첫 공백 전까지가 URL
            int spaceIndex = destination.indexOf(' ');
            int urlEnd = spaceIndex >= 0 ? destinationStart + spaceIndex : destinationEnd;
            links.add(new ImageLink(destinationStart, urlEnd, markdown.substring(destinationStart, urlEnd)));
            index = destinationEnd + 1;
        }
        return links;
    }

    // target 문자를 찾되 백슬래시 이스케이프(\], \{ 등)는 건너뛴다. 못 찾으면 -1.
    private static int scanEscaped(String text, int from, char target) {
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == target) {
                return i;
            }
        }
        return -1;
    }

    // 여는 괄호 깊이를 세며 짝이 맞는 닫는 )의 위치를 찾는다. URL에 괄호가 들어가도 안전하다. 못 찾으면 -1.
    private static int scanBalancedParens(String text, int from) {
        int depth = 0;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                if (depth == 0) {
                    return i;
                }
                depth--;
            }
        }
        return -1;
    }
}
