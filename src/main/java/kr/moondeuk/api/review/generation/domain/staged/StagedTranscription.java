package kr.moondeuk.api.review.generation.domain.staged;

import java.util.List;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;

// 단계 파이프라인 전사 산출물 — text 는 비지 않은 창을 빈 줄로 이어 붙인 전사본 1개(쪽마다 <<<PAGE n>>>).
// 운영 단계 생성(StagedQuizGenerator)과 워크벤치 실행 기록(StagedRun)이 같이 쓴다
public record StagedTranscription(List<Window> windows, String text, int chars, long durationMs,
                                  List<LlmCallRecord> calls) {

    public StagedTranscription {
        windows = windows == null ? List.of() : List.copyOf(windows);
        calls = calls == null ? List.of() : List.copyOf(calls);
    }

    // 전사 창 하나 — chars 는 받아 적은 글자 수, blank 는 빈 창(전사본에서 제외)
    // returnedPages: 창 호출 응답의 페이지 항목 수(모르면 -1). perPage: 항목 수가 보낸 쪽수보다 적어(모델이 페이지를 건너뜀) 쪽별로
    // 다시 전사했는지 — 그러면 chars·durationMs 는 쪽별 재전사 결과·합계
    public record Window(int pageStart, int pageEnd, int chars, boolean blank, long durationMs, int returnedPages,
                         boolean perPage) {

        public Window(int pageStart, int pageEnd, int chars, boolean blank, long durationMs) {
            this(pageStart, pageEnd, chars, blank, durationMs, -1, false);
        }
    }
}
