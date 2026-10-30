package kr.moondeuk.api.review.generation.domain.staged;

import java.util.List;

// 단어장 청크의 항목 하나(DEV-658) — term 은 단어·숙어, meaning 은 뜻. evidence 는 원문 해당 행(파싱) 또는 단어가 든 문장(LLM 폴백),
// pages 는 그 근거의 쪽수(쪽 정보 없는 자료는 빈 목록), evidenceMatched 는 근거를 청크 원문에서 찾았는지.
public record VocabEntry(String term, String meaning, String evidence, List<Integer> pages, boolean evidenceMatched) {

    public VocabEntry {
        evidence = evidence == null ? "" : evidence;
        pages = pages == null ? List.of() : List.copyOf(pages);
    }

    public VocabEntry located(EvidenceLocator.Location location) {
        return new VocabEntry(term, meaning, evidence, location.pages(), location.matched());
    }
}
