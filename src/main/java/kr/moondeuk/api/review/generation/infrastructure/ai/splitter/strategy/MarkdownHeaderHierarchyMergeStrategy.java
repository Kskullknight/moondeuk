package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 헤더 절단 결과의 자잘한 섹션(min 미만)을 헤더 계층을 존중하며 병합하는 데코레이터.
// 섹션 첫 줄을 재파싱해 헤더 트리를 복원해 bottom-up으로 병합하므로, inner는 "섹션 첫 줄 = 헤더" 출력 계약을
// 지켜야 한다 — MarkdownHeaderSplitStrategy 또는 그 계약을 보존하는 데코레이터(MarkdownSectionCapStrategy).
// 크기는 String.length() 기준 UTF-16 코드 유닛 — 한글 등 BMP 문자는 1, emoji·일부 확장 한자는 2로 센다.
// min은 병합 트리거일 뿐 하한 보장이 아니고, max는 병합 결과의 상한일 뿐이라
// 원래 max를 넘는 단일 섹션은 쪼개지 않고 그대로 통과한다.
public class MarkdownHeaderHierarchyMergeStrategy implements SplitStrategy {

    // MarkdownHeaderSplitStrategy.HEADER와 같은 정의 — 헤더 규칙이 바뀌면 함께 바꿀 것
    private static final Pattern HEADER = Pattern.compile("^(#{1,6})(\\s.*)?$");
    private static final String JOIN = "\n\n";

    private final SplitStrategy inner;
    private final int minChars;
    private final int maxChars;
    private final int forceMergeChars;

    public MarkdownHeaderHierarchyMergeStrategy(SplitStrategy inner,
                                                int minChars, int maxChars, int forceMergeChars) {
        if (minChars <= 0) {
            throw new IllegalArgumentException("min은 1 이상이어야 합니다: " + minChars);
        }
        if (maxChars < minChars) {
            throw new IllegalArgumentException("max는 min 이상이어야 합니다: min=" + minChars + ", max=" + maxChars);
        }
        if (forceMergeChars < 0 || forceMergeChars > minChars) {
            throw new IllegalArgumentException(
                    "forceMerge는 0 이상 min 이하여야 합니다: min=" + minChars + ", forceMerge=" + forceMergeChars);
        }
        this.inner = Objects.requireNonNull(inner, "inner");
        this.minChars = minChars;
        this.maxChars = maxChars;
        this.forceMergeChars = forceMergeChars;
    }

    @Override
    public List<Chunk> split(String text) {
        List<Chunk> sections = inner.split(text);
        if (sections.size() <= 1) {
            return sections;
        }
        return emit(buildTree(sections)).stream()
                .map(piece -> Chunk.of(piece.text()))
                .toList();
    }

    // 가상 루트(level 0) 아래에 헤더 레벨로 트리를 세운다.
    // 레벨을 건너뛴 헤더(h1→h3)는 가장 가까운 상위 헤더의 자식이 된다.
    private static Node buildTree(List<Chunk> sections) {
        Node root = new Node(0, null);
        Deque<Node> stack = new ArrayDeque<>();
        stack.push(root);
        for (Chunk section : sections) {
            int level = headerLevel(section.getText());
            if (level == 0) {
                // preamble(첫 줄이 헤더 아님) — 루트 직속 리프. 스택에 올리지 않아 자식을 가질 수 없다.
                root.children().add(new Node(0, section.getText()));
                continue;
            }
            while (stack.peek().level() >= level) {
                stack.pop();
            }
            Node node = new Node(level, section.getText());
            stack.peek().children().add(node);
            stack.push(node);
        }
        return root;
    }

    private static int headerLevel(String sectionText) {
        int newline = sectionText.indexOf('\n');
        String firstLine = newline < 0 ? sectionText : sectionText.substring(0, newline);
        Matcher matcher = HEADER.matcher(firstLine);
        return matcher.matches() ? matcher.group(1).length() : 0;
    }

    // bottom-up 방출: 하나로 붕괴된 완결 서브트리만 상위 레벨의 병합 후보(mergeable)가 되고,
    // 여러 조각으로 남은 서브트리는 전부 봉인되어 꼬리가 다음 형제와 붙지 않는다.
    private List<Piece> emit(Node node) {
        List<Piece> units = new ArrayList<>();
        if (node.text() != null) {
            units.add(new Piece(node.text(), true));
        }
        for (Node child : node.children()) {
            List<Piece> pieces = emit(child);
            boolean complete = pieces.size() == 1;
            for (Piece piece : pieces) {
                units.add(new Piece(piece.text(), complete));
            }
        }
        return coalesce(units);
    }

    // 왼쪽부터 그리디 1패스. 병합 결과는 양쪽이 모두 병합 가능(완결)일 때만 다시 병합 후보가 된다 —
    // 봉인된 조각이 강제 병합으로 파편을 흡수해도 봉인은 유지되어, 봉인 경계가 연쇄 병합으로 뚫리지 않는다.
    private List<Piece> coalesce(List<Piece> units) {
        List<Piece> out = new ArrayList<>();
        for (Piece unit : units) {
            Piece last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && (canMerge(last, unit) || mustForceMerge(last, unit))) {
                out.set(out.size() - 1,
                        new Piece(last.text() + JOIN + unit.text(), last.mergeable() && unit.mergeable()));
            } else {
                out.add(unit);
            }
        }
        return out;
    }

    // 둘 다 min 이상이면 병합하지 않고(과병합 방지), 구분자 2자를 포함해 max 이하일 때만 병합한다.
    private boolean canMerge(Piece left, Piece right) {
        return left.mergeable() && right.mergeable()
                && (left.length() < minChars || right.length() < minChars)
                && left.length() + JOIN.length() + right.length() <= maxChars;
    }

    // 임계값 미만 파편은 봉인·max와 무관하게 이웃에 흡수한다 — "파편을 남기지 않는다"가 다른 규칙보다
    // 우선한다. 각 레벨의 coalesce에서 적용되므로 부모 units 밖(다른 부모 아래)으로는 넘어가지 않는다.
    // 임계값 0이면 항상 거짓(비활성).
    private boolean mustForceMerge(Piece left, Piece right) {
        return left.length() < forceMergeChars || right.length() < forceMergeChars;
    }

    private record Node(int level, String text, List<Node> children) {
        Node(int level, String text) {
            this(level, text, new ArrayList<>());
        }
    }

    private record Piece(String text, boolean mergeable) {
        int length() {
            return text.length();
        }
    }
}
