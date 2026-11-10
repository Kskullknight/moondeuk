package kr.moondeuk.api.review.generation.domain.sentence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Unit;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;

// 창 단위 문장 분할(DEV-694) — 큐의 청킹 워커는 전사 창이 도착할 때마다 그 창 하나만 분할한다. 헤더 붙이기·짧은 조각 병합이
// 같은 청크(창) 안에서만 일어나므로, 창을 한 번에 넘긴 분할과 창마다 따로 분할해 전역 번호·창 번호를 다시 매긴 결과가 같아야 한다.
class FragmentSplitterWindowEquivalenceTest {

    private static final List<String> WINDOWS = List.of(
            "<<<PAGE 1>>>\n# 1장 세포\n\n세포는 생명의 기본 단위다. 모든 생물은 세포로 이루어진다.\n\n짧다.\n"
                    + "<<<PAGE 2>>>\n세포막은 물질 출입을 조절한다! 선택적 투과성이 있다?",
            "<<<PAGE 3>>>\n네.\n\n## 2절 핵\n\n핵은 유전 물질을 담는다. 핵막은 이중막이다.",
            "<<<PAGE 4>>>\n",
            "<<<PAGE 5>>>\n```\ncode block. stays whole.\n\nsecond line.\n```\n\n미토콘드리아는 에너지를 만든다. 끝.");

    @Test
    void 창을_한_번에_분할한_결과와_창마다_분할해_번호를_다시_매긴_결과가_같다() {
        FragmentSplitter splitter = new FragmentSplitter(Unit.SENTENCE, 20);

        List<Fragment> whole = splitter.split(WINDOWS.stream().map(Chunk::of).toList());

        List<Fragment> perWindow = new ArrayList<>();
        for (int w = 0; w < WINDOWS.size(); w++) {
            for (Fragment local : splitter.split(List.of(Chunk.of(WINDOWS.get(w))))) {
                perWindow.add(new Fragment(perWindow.size(), w, local.pageLabel(), local.text()));
            }
        }

        assertThat(perWindow).isNotEmpty().containsExactlyElementsOf(whole);
    }
}
