package kr.moondeuk.api.review.generation.domain.staged;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;

// 단어장 청크 결정적 파싱(DEV-658) — LLM 없이 줄마다 단어·뜻을 뽑는다. 두 형식을 읽는다:
//   1) 마크다운 표 행 "| 2 | abandon | 버리다 |" — 숫자뿐인 셀(번호 열)은 건너뛰고, 남은 첫 셀이 단어, 마지막 셀이 뜻.
//      헤더(번호·단어·뜻 같은 열 이름)와 구분선(|---|)은 항목이 아니다. 닫는 | 가 없는 행은 청크 경계에서 잘린 행이라 버린다.
//   2) "단어 — 뜻" 줄 — 구분자는 —·–·-·:·탭. 설명문이 걸리지 않게 단어는 MAX_TERM_WORDS 어절·MAX_TERM_CHARS 자 이하만 받는다.
// 뜻의 품사 표시(prop.·vi·[동] 등)는 지우고(cleanMeaning), 글자가 없거나(빈 셀) 스프레드시트 오류 값(#ERROR!)이면 버린다. evidence 는 원문 행 그대로(쪽수는 호출 측이 EvidenceLocator 로 붙인다).
public final class VocabParser {

    static final int MAX_TERM_WORDS = 4;
    static final int MAX_TERM_CHARS = 40;
    private static final Pattern SEPARATOR_ROW = Pattern.compile("^\\|[\\s|:\\-]+\\|?$");
    private static final Pattern NUMBER = Pattern.compile("^\\d+\\.?$");
    private static final Pattern PAIR = Pattern.compile("^(.+?)\\s*(?:\\s[—–\\-]\\s|\\s?:\\s|\\t)\\s*(.+)$");
    // 스프레드시트 오류 값(#ERROR!, #N/A, #VALUE! 등) — 글자는 있지만 뜻이 아니다
    private static final Pattern ERROR_CELL = Pattern.compile("^#[A-Z0-9/]+[!?]?$");
    // 뜻 칸에 섞인 품사 표시(실측 2,997행 중 24행 — "prop.-의 안쪽에", "art.저", "vi 행동하다", "n,관념", "au-할 수 있다", "pr.어디").
    // 영문 약어는 뜻에 한글이 있을 때만 지운다 — 영영 단어장 뜻("a big dog")의 첫 단어를 약어로 오인하지 않게
    private static final String POS = "(?:vt|vi|v|n|a|ad|adj|adv|prep|prop|pr|pron|conj|cnj|art|aux|au|int|num)";
    private static final Pattern LEADING_POS = Pattern.compile("^(?:" + POS + "(?:[.,]\\s*|\\s+|(?=-)))+",
            Pattern.CASE_INSENSITIVE);
    // "aucan 의 과거" — 조동사 표시 au 가 뒤 영단어에 붙어 전사된 경우
    private static final Pattern GLUED_AUX = Pattern.compile("^au(?=[a-z]+\\s*의)");
    private static final Pattern INNER_POS = Pattern.compile("(?<![A-Za-z])" + POS + "\\.(?=[가-힣(\\-])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ONLY_POS = Pattern.compile("^(?:" + POS + "[.,]?\\s*)+$", Pattern.CASE_INSENSITIVE);
    private static final Pattern KOREAN_POS = Pattern.compile(
            "^[\\[(（]\\s*(?:명사|동사|형용사|부사|명|동|형|부|전|접|대|감|조|자|타)\\s*[\\])）]\\s*");
    private static final Pattern HANGUL = Pattern.compile("[가-힣]");
    private static final Set<String> HEADER_CELLS = Set.of("no", "no.", "번호", "단어", "영단어", "뜻", "의미", "word",
            "meaning", "숙어");

    private VocabParser() {
    }

    public static List<VocabEntry> parse(String text) {
        List<VocabEntry> entries = new ArrayList<>();
        if (text == null) {
            return entries;
        }
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.strip();
            VocabEntry entry = line.startsWith("|") ? tableRow(line) : pairLine(line);
            if (entry != null) {
                entries.add(entry);
            }
        }
        return entries;
    }

    // LLM 폴백(개념 단계 "단어: 뜻")의 결과를 항목으로 — 단어가 든 첫 문장을 근거·쪽수로 삼고, 청크 원문에 단어가 없으면 버린다
    // (모델이 지어냈을 수 있다 — 근거 못 찾은 문항 미저장 DEV-628 과 같은 취지). 비교는 EvidenceLocator 와 같은 정규화(글자·숫자만, 소문자)
    public static List<VocabEntry> fromConcepts(List<Concept> concepts, List<Fragment> sentences) {
        List<VocabEntry> entries = new ArrayList<>();
        for (Concept concept : concepts) {
            String term = concept.name() == null ? "" : concept.name().strip();
            String meaning = concept.definition() == null ? "" : cleanMeaning(concept.definition());
            String needle = EvidenceLocator.normalize(term);
            if (needle.isEmpty() || !hasLetter(meaning)) {
                continue;
            }
            sentences.stream()
                    .filter(sentence -> EvidenceLocator.normalize(sentence.text()).contains(needle))
                    .findFirst()
                    .ifPresent(sentence -> {
                        Integer page = FragmentSplitter.pageNumber(sentence.pageLabel());
                        entries.add(new VocabEntry(term, meaning, sentence.text(),
                                page == null ? List.of() : List.of(page), true));
                    });
        }
        return entries;
    }

    private static VocabEntry tableRow(String line) {
        if (!line.endsWith("|") || line.length() < 2 || SEPARATOR_ROW.matcher(line).matches()) {
            return null;
        }
        List<String> cells = new ArrayList<>();
        for (String cell : line.substring(1, line.length() - 1).split("\\|", -1)) {
            String value = cell.strip();
            if (!value.isEmpty() && !NUMBER.matcher(value).matches()) {
                cells.add(value);
            }
        }
        if (cells.size() < 2 || cells.stream().anyMatch(cell -> HEADER_CELLS.contains(cell.toLowerCase()))) {
            return null;
        }
        return entry(cells.get(0), cells.get(cells.size() - 1), line);
    }

    private static VocabEntry pairLine(String line) {
        Matcher matcher = PAIR.matcher(line);
        if (!matcher.matches()) {
            return null;
        }
        return entry(matcher.group(1).strip(), matcher.group(2).strip(), line);
    }

    private static VocabEntry entry(String term, String rawMeaning, String evidence) {
        String meaning = cleanMeaning(rawMeaning);
        if (!isTerm(term) || !hasLetter(meaning) || ERROR_CELL.matcher(meaning).matches()) {
            return null;
        }
        return new VocabEntry(term, meaning, evidence, List.of(), false);
    }

    // 품사 표시를 지운 뜻 — 근거(evidence)는 원문 행 그대로 둔다. 품사 약어뿐인 뜻은 빈 문자열(항목에서 빠진다)
    static String cleanMeaning(String meaning) {
        String cleaned = meaning.strip();
        if (ONLY_POS.matcher(cleaned).matches()) {
            return "";
        }
        cleaned = KOREAN_POS.matcher(cleaned).replaceFirst("");
        if (HANGUL.matcher(cleaned).find()) {
            cleaned = GLUED_AUX.matcher(cleaned).replaceFirst("");
            cleaned = LEADING_POS.matcher(cleaned).replaceFirst("");
            cleaned = INNER_POS.matcher(cleaned).replaceAll("");
        }
        return cleaned.strip();
    }

    static boolean hasHangul(String text) {
        return text != null && HANGUL.matcher(text).find();
    }

    private static boolean isTerm(String term) {
        return hasLetter(term) && term.length() <= MAX_TERM_CHARS && term.split("\\s+").length <= MAX_TERM_WORDS;
    }

    private static boolean hasLetter(String text) {
        return text != null && text.codePoints().anyMatch(Character::isLetter);
    }
}
