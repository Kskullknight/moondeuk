package kr.moondeuk.api.review.generation.domain.sentence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;

// 개념 단위 실험(워크벤치)의 미세 분할 — 생성 단위 청크(md 섹션·전사 5쪽 창)는 개념보다 굵어 "클러스터 = 개념" 이 성립하지
// 않았다(10/13). 그래서 임베딩·경계 판정·LLM 분할의 입력은 청크가 아니라 그 안을 단락(기본)·문장으로 더 자른 조각이다.
// 규칙: 코드 펜스 안은 자르지 않는다 / 마크다운 헤더만 있는 조각은 뒤 단락에 붙인다 / minChars 미만 조각은 앞 조각(없으면 뒤)에
// 붙인다(같은 청크 안에서만) / 전사 청크의 <<<PAGE>>> 는 먼저 떼어 청크 안 페이지 번호(p1, p2…)를 라벨로 남긴다.
// 조각은 문서 순 0-base index 와 출처 청크 index 를 가진다 — 결과의 Provenance·Group 은 청크 index 로 투영한다.
// MarkdownSectionCapStrategy 의 경계 규칙(단락→줄→문장)과 같은 발상이지만 그쪽은 private static 이라 여기서 다시 쓴다.
public final class FragmentSplitter {

    public enum Unit {
        PARAGRAPH, SENTENCE, CHUNK;

        public static Unit from(String value) {
            try {
                return valueOf(value.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("fragmentUnit 은 paragraph, sentence, chunk 중 하나: " + value);
            }
        }
    }

    // pageLabel: 전사 청크 안 페이지 번호("p1"…), 구분자가 없는 청크(md·txt)는 null
    public record Fragment(int index, int chunkIndex, String pageLabel, String text) {

        public int chars() {
            return text.length();
        }
    }

    static final String PAGE_DELIMITER = "<<<PAGE>>>";
    // 운영 전사본은 번호 없는 <<<PAGE>>>, 워크벤치 단계 파이프라인 전사본은 실제 쪽수를 단 <<<PAGE n>>>
    private static final Pattern PAGE_SPLIT = Pattern.compile("(?m)^<<<PAGE(?: (\\d+))?>>>[ \\t]*\\r?\\n?");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?。])\\s+");
    private static final Pattern HEADER_LINE = Pattern.compile("^#{1,6}(\\s.*)?$");

    private final Unit unit;
    private final int minChars;

    public FragmentSplitter(Unit unit, int minChars) {
        if (minChars < 1) {
            throw new IllegalArgumentException("minFragmentChars 는 1 이상: " + minChars);
        }
        this.unit = unit;
        this.minChars = minChars;
    }

    public List<Fragment> split(List<Chunk> chunks) {
        List<Raw> raws = new ArrayList<>();
        for (int c = 0; c < chunks.size(); c++) {
            raws.addAll(fragmentsOf(c, chunks.get(c).getText()));
        }
        List<Raw> merged = mergeShort(attachHeaders(raws));
        List<Fragment> result = new ArrayList<>(merged.size());
        for (Raw raw : merged) {
            result.add(new Fragment(result.size(), raw.chunk, raw.page, raw.text));
        }
        return List.copyOf(result);
    }

    private List<Raw> fragmentsOf(int chunkIndex, String chunkText) {
        List<Page> pages = pages(chunkText);
        List<Raw> raws = new ArrayList<>();
        if (unit == Unit.CHUNK) {
            String joined = String.join("\n\n", pages.stream().map(page -> page.text().strip()).toList()).strip();
            if (!joined.isBlank()) {
                raws.add(new Raw(chunkIndex, null, joined));
            }
            return raws;
        }
        for (Page page : pages) {
            for (String paragraph : paragraphs(page.text())) {
                if (unit == Unit.SENTENCE && !isFence(paragraph)) {
                    for (String sentence : SENTENCE_END.split(paragraph)) {
                        addIfText(raws, chunkIndex, page.label(), sentence);
                    }
                } else {
                    addIfText(raws, chunkIndex, page.label(), paragraph);
                }
            }
        }
        return raws;
    }

    private static void addIfText(List<Raw> raws, int chunkIndex, String label, String text) {
        String stripped = text.strip();
        if (!stripped.isEmpty()) {
            raws.add(new Raw(chunkIndex, label, stripped));
        }
    }

    // 실제 쪽수 구분자 — 단계 파이프라인 전사가 페이지 본문 앞에 붙인다
    public static String pageMarker(int page) {
        return "<<<PAGE " + page + ">>>";
    }

    // 라벨 "p12" → 12, 라벨이 없거나 형식이 다르면 null
    public static Integer pageNumber(String pageLabel) {
        if (pageLabel == null || !pageLabel.matches("p\\d+")) {
            return null;
        }
        return Integer.valueOf(pageLabel.substring(1));
    }

    // 구분자가 없으면 청크 전체가 라벨 없는 한 페이지. 있으면 구분자 뒤 본문마다 라벨 — 번호 붙은 구분자는 그 쪽수(p12), 번호 없는
    // 구분자는 등장 순서(p1, p2…). 구분자 앞 머리말은 라벨 없이 유지
    private static List<Page> pages(String chunkText) {
        Matcher matcher = PAGE_SPLIT.matcher(chunkText);
        List<Page> pages = new ArrayList<>();
        int cursor = 0;
        String label = null;
        int ordinal = 0;
        while (matcher.find()) {
            addPage(pages, label, chunkText.substring(cursor, matcher.start()));
            ordinal++;
            label = "p" + (matcher.group(1) == null ? ordinal : Integer.parseInt(matcher.group(1)));
            cursor = matcher.end();
        }
        if (ordinal == 0) {
            return List.of(new Page(null, chunkText));
        }
        addPage(pages, label, chunkText.substring(cursor));
        return pages;
    }

    private static void addPage(List<Page> pages, String label, String text) {
        if (!text.isBlank()) {
            pages.add(new Page(label, text));
        }
    }

    // 빈 줄 경계로 단락을 나눈다 — 코드 펜스(```) 안의 빈 줄은 경계가 아니다
    private static List<String> paragraphs(String text) {
        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inFence = false;
        for (String line : text.split("\\r?\\n", -1)) {
            if (line.strip().startsWith("```")) {
                inFence = !inFence;
            }
            if (!inFence && line.isBlank()) {
                flush(result, current);
                continue;
            }
            if (current.length() > 0) {
                current.append('\n');
            }
            current.append(line);
        }
        flush(result, current);
        return result;
    }

    private static void flush(List<String> result, StringBuilder current) {
        String paragraph = current.toString().strip();
        if (!paragraph.isEmpty()) {
            result.add(paragraph);
        }
        current.setLength(0);
    }

    private static boolean isFence(String paragraph) {
        return paragraph.startsWith("```");
    }

    // 헤더 줄만 있는 조각은 같은 청크의 다음 조각 앞에 붙인다 — 헤더는 뒤 본문의 제목이고 홀로는 개념 근거가 못 된다
    private static List<Raw> attachHeaders(List<Raw> raws) {
        List<Raw> result = new ArrayList<>(raws.size());
        Raw pendingHeader = null;
        for (Raw raw : raws) {
            Raw current = raw;
            if (pendingHeader != null) {
                current = pendingHeader.chunk == raw.chunk
                        ? new Raw(raw.chunk, pendingHeader.page != null ? pendingHeader.page : raw.page,
                                pendingHeader.text + "\n\n" + raw.text)
                        : raw;
                if (pendingHeader.chunk != raw.chunk) {
                    result.add(pendingHeader);
                }
                pendingHeader = null;
            }
            if (isHeaderOnly(current.text)) {
                pendingHeader = current;
            } else {
                result.add(current);
            }
        }
        if (pendingHeader != null) {
            result.add(pendingHeader);
        }
        return result;
    }

    private static boolean isHeaderOnly(String text) {
        for (String line : text.split("\n")) {
            if (!line.isBlank() && !HEADER_LINE.matcher(line.strip()).matches()) {
                return false;
            }
        }
        return true;
    }

    // minChars 미만 조각은 같은 청크의 앞 조각에 붙이고, 앞이 없으면 다음 조각 앞에 붙인다. 청크에 홀로 남으면 그대로 둔다
    private List<Raw> mergeShort(List<Raw> raws) {
        List<Raw> result = new ArrayList<>(raws.size());
        Raw carry = null;
        for (Raw raw : raws) {
            Raw current = raw;
            if (carry != null) {
                if (carry.chunk == raw.chunk) {
                    current = new Raw(raw.chunk, carry.page != null ? carry.page : raw.page, carry.text + "\n\n" + raw.text);
                } else {
                    result.add(carry);
                }
                carry = null;
            }
            if (current.text.length() >= minChars) {
                result.add(current);
                continue;
            }
            Raw previous = result.isEmpty() ? null : result.get(result.size() - 1);
            if (previous != null && previous.chunk == current.chunk) {
                result.set(result.size() - 1, new Raw(previous.chunk, previous.page, previous.text + "\n\n" + current.text));
            } else {
                carry = current;
            }
        }
        if (carry != null) {
            result.add(carry);
        }
        return result;
    }

    private record Raw(int chunk, String page, String text) {
    }

    private record Page(String label, String text) {
    }
}
