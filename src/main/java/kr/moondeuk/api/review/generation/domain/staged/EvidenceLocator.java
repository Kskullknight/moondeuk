package kr.moondeuk.api.review.generation.domain.staged;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;

// 근거 원문 → 쪽수. 모델이 옮긴 evidence 를 청크 문장들에서 찾아, 걸친 문장의 쪽수 라벨(p12)을 모은다. 쪽수는 모델에게 묻지 않는다.
// 비교는 공백·문장부호·마크다운 기호를 지운 문자열끼리 — 모델이 띄어쓰기·줄바꿈·글머리표를 바꿔 옮겨도 맞는다. evidence 가 "…" 나
// 줄바꿈으로 여러 조각이면 조각마다 찾는다. 조각마다 그대로 있으면 일치, 아니면 가장 길게 겹치는 구간이 조각의 MATCH_RATIO 이상일 때
// 일치로 친다. 조각 글자 수 기준 MATCH_RATIO 이상을 찾으면 matched — 못 찾으면 청크 전체 쪽수를 돌려준다(근거를 지어냈을 수 있다는 신호).
public final class EvidenceLocator {

    static final double MATCH_RATIO = 0.8;
    // 정규화 후 이보다 짧은 조각은 어디에나 걸려 위치 근거가 못 된다
    static final int MIN_PIECE_CHARS = 6;
    // 조각이 전부 짧을 때 근거 전체를 그대로 찾는 하한 — 한두 글자는 우연히 걸린다
    static final int MIN_WHOLE_CHARS = 3;

    private EvidenceLocator() {
    }

    // pages: 오름차순 쪽수(쪽수 라벨이 없는 자료면 빈 목록). matched: 근거를 원문에서 찾았는지
    public record Location(List<Integer> pages, boolean matched) {
        public Location {
            pages = List.copyOf(pages);
        }
    }

    public static Location locate(String evidence, List<Fragment> sentences) {
        Normalized text = Normalized.of(sentences);
        List<String> pieces = pieces(evidence);
        int total = pieces.stream().mapToInt(String::length).sum();
        if (text.chars.isEmpty()) {
            return new Location(allPages(sentences), false);
        }
        if (total == 0) {
            // 조각이 전부 MIN_PIECE_CHARS 미만(불릿 한 줄짜리 노트) — 근거 전체가 그대로 들어 있을 때만 일치. 부분 겹침은 안 본다
            String whole = normalize(evidence == null ? "" : evidence);
            int at = whole.length() < MIN_WHOLE_CHARS ? -1 : text.chars.indexOf(whole);
            if (at < 0) {
                return new Location(allPages(sentences), false);
            }
            TreeSet<Integer> pages = new TreeSet<>();
            for (int i = at; i < at + whole.length(); i++) {
                Integer page = FragmentSplitter.pageNumber(sentences.get(text.owner.get(i)).pageLabel());
                if (page != null) {
                    pages.add(page);
                }
            }
            return new Location(List.copyOf(pages), true);
        }
        TreeSet<Integer> pages = new TreeSet<>();
        int found = 0;
        for (String piece : pieces) {
            int[] span = find(text.chars, piece);
            if (span == null) {
                continue;
            }
            found += span[1] - span[0];
            for (int i = span[0]; i < span[1]; i++) {
                Integer page = FragmentSplitter.pageNumber(sentences.get(text.owner.get(i)).pageLabel());
                if (page != null) {
                    pages.add(page);
                }
            }
        }
        if (found < total * MATCH_RATIO) {
            return new Location(allPages(sentences), false);
        }
        return new Location(List.copyOf(pages), true);
    }

    // 조각 안에서 [시작, 끝) — 그대로 있으면 그 위치, 없으면 가장 긴 공통 부분 문자열이 조각의 MATCH_RATIO 이상일 때 그 구간
    private static int[] find(String haystack, String piece) {
        int exact = haystack.indexOf(piece);
        if (exact >= 0) {
            return new int[] {exact, exact + piece.length()};
        }
        int bestLength = 0;
        int bestEnd = 0;
        int[] previous = new int[piece.length() + 1];
        int[] current = new int[piece.length() + 1];
        for (int i = 1; i <= haystack.length(); i++) {
            char c = haystack.charAt(i - 1);
            for (int j = 1; j <= piece.length(); j++) {
                current[j] = c == piece.charAt(j - 1) ? previous[j - 1] + 1 : 0;
                if (current[j] > bestLength) {
                    bestLength = current[j];
                    bestEnd = i;
                }
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        if (bestLength < piece.length() * MATCH_RATIO) {
            return null;
        }
        return new int[] {bestEnd - bestLength, bestEnd};
    }

    private static List<String> pieces(String evidence) {
        List<String> pieces = new ArrayList<>();
        if (evidence == null) {
            return pieces;
        }
        for (String raw : evidence.split("…|\\.\\.\\.|\\r?\\n")) {
            String piece = normalize(raw);
            if (piece.length() >= MIN_PIECE_CHARS) {
                pieces.add(piece);
            }
        }
        return pieces;
    }

    private static List<Integer> allPages(List<Fragment> sentences) {
        TreeSet<Integer> pages = new TreeSet<>();
        for (Fragment sentence : sentences) {
            Integer page = FragmentSplitter.pageNumber(sentence.pageLabel());
            if (page != null) {
                pages.add(page);
            }
        }
        return List.copyOf(pages);
    }

    // 글자·숫자만 남기고 소문자로 — 공백·문장부호·마크다운 기호(#*`|>-_ 등) 차이를 지운다
    static String normalize(String text) {
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().filter(Character::isLetterOrDigit).map(Character::toLowerCase).forEach(out::appendCodePoint);
        return out.toString();
    }

    // 청크 문장을 정규화해 이은 문자열과, 글자마다 그 글자가 속한 문장 위치
    private record Normalized(String chars, List<Integer> owner) {

        static Normalized of(List<Fragment> sentences) {
            StringBuilder chars = new StringBuilder();
            List<Integer> owner = new ArrayList<>();
            for (int s = 0; s < sentences.size(); s++) {
                String normalized = normalize(sentences.get(s).text());
                chars.append(normalized);
                for (int i = 0; i < normalized.length(); i++) {
                    owner.add(s);
                }
            }
            return new Normalized(chars.toString(), owner);
        }
    }
}
