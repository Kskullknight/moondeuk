package kr.moondeuk.api.review.generation.domain;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.text.BreakIterator;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.Locale;

// 퀴즈 폴더 이름 규칙(DEV-293):
// NFC 정규화 → trim → (파일 유래만) 마지막 확장자 제거 → 빈 이름 기본값 대체 → 상한 잘라냄.
// NFC 가 먼저다 — macOS 파일명은 자모 분리형(NFD)으로 올라와 LIKE·equals 에 걸리지 않고(DEV-674),
// 상한(UTF-16 길이)도 완성형 기준으로 재야 한다.
// 업로드 허용 타입이 제한되어 파일명에는 항상 확장자가 있다고 보고,
// 화이트리스트 없이 마지막 점 뒤를 제거한다.
// 상한 절단은 자소(grapheme) 경계에서만 일어난다 —
// 서로게이트 페어·ZWJ 이모지·결합 문자를 중간에서 쪼개지 않는다.
@Component
public class FolderNamingPolicy {

    private final int maxLength;
    private final String defaultName;

    public FolderNamingPolicy(@Value("${app.review.folder-name.max-length}") int maxLength,
                              @Value("${app.review.folder-name.default-name}") String defaultName) {
        this.maxLength = maxLength;
        this.defaultName = defaultName;
    }

    public String fromUserInput(String name) {
        return truncate(toNfc(name).trim());
    }

    public String fromFileName(String fileName) {
        return fileName == null ? normalize(null) : normalize(stripLastExtension(toNfc(fileName).trim()));
    }

    public String fromNotionTitle(String title) {
        return title == null ? normalize(null) : normalize(toNfc(title));
    }

    private static String toNfc(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFC);
    }

    // 이미지(스캔 PDF) 묶음의 임시 이름(DEV-567) — "MM/dd 사진 문제집". 클라가 아닌 서버가 짓는다.
    // 생성 완료 시 AI 제목으로 대체되는 표시용이라 장수는 싣지 않는다(페이지 수 메타가 없고
    // 요청 경로에서 S3 다운로드로 세는 건 202 응답을 늦춘다).
    public String forImages(LocalDate date) {
        return truncate(String.format("%02d/%02d 사진 문제집", date.getMonthValue(), date.getDayOfMonth()));
    }

    // 접미사(" 외 N개")는 항상 보존하고, 상한 초과 시 첫 이름 쪽을 줄인다.
    public String compose(String first, int restCount) {
        if (restCount == 0) {
            return truncate(first);
        }
        String suffix = " 외 " + restCount + "개";
        String base = cutAtGraphemeBoundary(first, maxLength - suffix.length());
        return base + suffix;
    }

    private String normalize(String name) {
        if (name == null) {
            return defaultName;
        }
        String trimmed = name.trim();
        return trimmed.isEmpty() ? defaultName : truncate(trimmed);
    }

    private String stripLastExtension(String fileName) {
        int lastDot = fileName.lastIndexOf('.');
        return lastDot < 0 ? fileName : fileName.substring(0, lastDot);
    }

    private String truncate(String name) {
        return cutAtGraphemeBoundary(name, maxLength);
    }

    // 상한을 넘으면 상한 이하의 가장 가까운 자소 경계에서 자른다
    // (UTF-16 길이 상한은 유지).
    // 첫 자소 자체가 limit을 넘으면 0 경계까지 물러나 빈 문자열을 반환한다.
    private String cutAtGraphemeBoundary(String name, int limit) {
        if (name.length() <= limit) {
            return name;
        }
        BreakIterator it = BreakIterator.getCharacterInstance(Locale.ROOT);
        it.setText(name);
        int cut = it.isBoundary(limit) ? limit : it.preceding(limit);
        return name.substring(0, cut);
    }
}
