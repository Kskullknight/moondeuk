package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

// 헤더 절단 결과 중 상한(maxChars)을 넘는 섹션을 잘라 청크 크기의 상한을 보장하는 데코레이터 (DEV-441).
// 헤더 분할은 저자가 그은 경계라 크기 상한이 없고, 청크는 임베딩·세그먼트 재분할의 원자 단위라 상한이 없으면
// 뒤 단계가 종료를 보장하지 못한다. 절단 후보는 저자 경계에 가까운 순 — 문단(빈 줄) → 줄 → 문장 → 강제.
// 코드 펜스 안은 절대 자르지 않고(마크다운 파손·문맥 단절), 상한을 넘는 펜스 블록은 홀로 초과 방출한다.
// 잘린 조각마다 원래 헤더 줄을 접두해 계층 병합의 "섹션 첫 줄 = 헤더" 계약을 지킨다 (형제 노드로 취급됨).
// 크기는 String.length() 기준 — 다른 전략과 동일.
@Slf4j
public class MarkdownSectionCapStrategy implements SplitStrategy {

    // MarkdownHeaderSplitStrategy.HEADER와 같은 정의 — 헤더 규칙이 바뀌면 함께 바꿀 것
    private static final Pattern HEADER = Pattern.compile("^#{1,6}(\\s.*)?$");
    private static final Pattern FENCE = Pattern.compile("^\\s*(```|~~~).*$");
    private static final Pattern SENTENCE_BREAK = Pattern.compile("(?<=[.!?。])\\s+");

    private static final String PARAGRAPH_SEP = "\n\n";
    private static final String LINE_SEP = "\n";
    private static final String SENTENCE_SEP = " ";

    private final SplitStrategy inner;
    private final int maxChars;

    public MarkdownSectionCapStrategy(SplitStrategy inner, int maxChars) {
        if (maxChars <= 0) {
            throw new IllegalArgumentException("섹션 상한은 1 이상이어야 합니다: " + maxChars);
        }
        this.inner = Objects.requireNonNull(inner, "inner");
        this.maxChars = maxChars;
    }

    @Override
    public List<Chunk> split(String text) {
        List<Chunk> out = new ArrayList<>();
        for (Chunk section : inner.split(text)) {
            if (section.getText().length() <= maxChars) {
                out.add(section);
            } else {
                cap(section.getText()).forEach(piece -> out.add(Chunk.of(piece)));
            }
        }
        return out;
    }

    private List<String> cap(String section) {
        int newline = section.indexOf('\n');
        String firstLine = newline < 0 ? section : section.substring(0, newline);
        String header = HEADER.matcher(firstLine).matches() ? firstLine : null;
        String body = header == null ? section : (newline < 0 ? "" : section.substring(newline + 1));

        int prefixLength = header == null ? 0 : header.length() + LINE_SEP.length();
        // 헤더만으로 상한을 채우는 극단 케이스 — 본문을 1자씩 자를 순 없으니 최소 예산을 보장한다
        int budget = Math.max(1, maxChars - prefixLength);
        // 균등 배분 목표 — 그리디로 꽉 채우면 마지막에 파편이 남으므로 조각 수를 먼저 정하고 크기를 나눈다
        int pieceCount = Math.max(1, ceilDiv(body.length(), budget));
        int target = ceilDiv(body.length(), pieceCount);

        List<String> pieces = pack(degrade(parseUnits(body), budget), target);
        if (header == null) {
            return pieces;
        }
        return pieces.stream().map(piece -> header + LINE_SEP + piece).toList();
    }

    // 본문을 문단·펜스 블록 단위로 나눈다. 펜스 블록은 빈 줄을 품어도 하나의 원자 단위.
    private static List<Unit> parseUnits(String body) {
        List<Unit> units = new ArrayList<>();
        List<String> buffer = new ArrayList<>();
        boolean inFence = false;
        for (String line : body.split("\n", -1)) {
            if (inFence) {
                buffer.add(line);
                if (FENCE.matcher(line).matches()) {
                    units.add(new Unit(String.join(LINE_SEP, buffer), PARAGRAPH_SEP, true));
                    buffer.clear();
                    inFence = false;
                }
                continue;
            }
            if (FENCE.matcher(line).matches()) {
                flushParagraph(units, buffer);
                buffer.add(line);
                inFence = true;
                continue;
            }
            if (line.isBlank()) {
                flushParagraph(units, buffer);
                continue;
            }
            buffer.add(line);
        }
        // 닫히지 않은 펜스는 문단으로 취급하되 잘리지 않도록 펜스 표시는 유지한다
        if (!buffer.isEmpty()) {
            units.add(new Unit(String.join(LINE_SEP, buffer), PARAGRAPH_SEP, inFence));
        }
        return units;
    }

    private static void flushParagraph(List<Unit> units, List<String> buffer) {
        if (!buffer.isEmpty()) {
            units.add(new Unit(String.join(LINE_SEP, buffer), PARAGRAPH_SEP, false));
            buffer.clear();
        }
    }

    // 예산을 넘는 단위를 더 작은 경계로 내린다: 문단 → 줄 → 문장 → 강제. 펜스는 내리지 않는다.
    private static List<Unit> degrade(List<Unit> units, int budget) {
        List<Unit> out = new ArrayList<>();
        for (Unit unit : units) {
            if (unit.text().length() <= budget || unit.fenced()) {
                out.add(unit);
                continue;
            }
            boolean first = true;
            for (String line : unit.text().split("\n", -1)) {
                String sep = first ? unit.separatorBefore() : LINE_SEP;
                first = false;
                if (line.length() <= budget) {
                    out.add(new Unit(line, sep, false));
                    continue;
                }
                boolean firstSentence = true;
                for (String sentence : SENTENCE_BREAK.split(line)) {
                    String sentenceSep = firstSentence ? sep : SENTENCE_SEP;
                    firstSentence = false;
                    if (sentence.length() <= budget) {
                        out.add(new Unit(sentence, sentenceSep, false));
                        continue;
                    }
                    out.addAll(hardCut(sentence, sentenceSep, budget));
                }
            }
        }
        return out;
    }

    // 경계가 전혀 없는 긴 토큰 — 균등 크기로 강제 절단
    private static List<Unit> hardCut(String text, String separatorBefore, int budget) {
        int count = ceilDiv(text.length(), budget);
        int size = ceilDiv(text.length(), count);
        List<Unit> out = new ArrayList<>();
        for (int start = 0; start < text.length(); start += size) {
            String piece = text.substring(start, Math.min(text.length(), start + size));
            out.add(new Unit(piece, start == 0 ? separatorBefore : "", false));
        }
        return out;
    }

    // 목표 크기까지 그리디로 채운다. 예산을 넘는 펜스 블록은 홀로 방출한다.
    private static List<String> pack(List<Unit> units, int target) {
        List<String> pieces = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (Unit unit : units) {
            if (unit.fenced() && unit.text().length() > target) {
                flushPiece(pieces, current);
                if (log.isWarnEnabled()) {
                    log.warn("코드 펜스 블록이 섹션 상한을 넘어 홀로 방출됨 [length={}]", unit.text().length());
                }
                pieces.add(unit.text());
                continue;
            }
            if (current.isEmpty()) {
                current.append(unit.text());
                continue;
            }
            if (current.length() + unit.separatorBefore().length() + unit.text().length() <= target) {
                current.append(unit.separatorBefore()).append(unit.text());
            } else {
                flushPiece(pieces, current);
                current.append(unit.text());
            }
        }
        flushPiece(pieces, current);
        return pieces;
    }

    private static void flushPiece(List<String> pieces, StringBuilder current) {
        if (!current.isEmpty()) {
            pieces.add(current.toString());
            current.setLength(0);
        }
    }

    private static int ceilDiv(int amount, int divisor) {
        return (amount + divisor - 1) / divisor;
    }

    private record Unit(String text, String separatorBefore, boolean fenced) {
    }
}
