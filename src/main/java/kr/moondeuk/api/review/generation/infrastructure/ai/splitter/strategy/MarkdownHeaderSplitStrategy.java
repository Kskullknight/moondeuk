package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

// 마크다운 헤더를 경계로 문서를 섹션(자기 헤더 + 본문)으로 자르는 전략.
// 크기 조정은 하지 않는다 — 절단 기준은 저자가 그은 구조 경계 하나다.
// 코드 펜스는 아직 고려하지 않으므로 펜스 안의 # 줄도 헤더로 절단된다.
public class MarkdownHeaderSplitStrategy implements SplitStrategy {

    private static final Pattern HEADER = Pattern.compile("^#{1,6}(\\s.*)?$");

    @Override
    public List<Chunk> split(String text) {
        List<Chunk> chunks = new ArrayList<>();
        List<String> section = new ArrayList<>();
        for (String line : normalize(text).split("\n", -1)) {
            if (HEADER.matcher(line).matches()) {
                flush(chunks, section);
            }
            section.add(line);
        }
        flush(chunks, section);
        return chunks;
    }

    private static String normalize(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    // 섹션 끝의 공백뿐인 줄만 잘라내고 방출한다 — 마지막 본문 줄의 줄 끝 공백(강제 줄바꿈)은 보존된다.
    private static void flush(List<Chunk> chunks, List<String> section) {
        int end = section.size();
        while (end > 0 && section.get(end - 1).isBlank()) {
            end--;
        }
        if (end > 0) {
            chunks.add(Chunk.of(String.join("\n", section.subList(0, end))));
        }
        section.clear();
    }
}
