package kr.moondeuk.api.review.generation.queue.application;

// 생성 파이프라인 큐 논리 이름(DEV-694) — app.queue.queues.<이름> 스펙과 인프라 큐 이름이 이것을 따른다.
//   ⓪ prepare-file      파일 하나: 창 자르기(PDF 계열) 또는 원문 창 0(md·txt)
//   ① transcribe-window 창 하나 전사          (+ transcribe-window-dlq: 끝내 실패한 창을 빈 창으로 기록)
//   ② chunk-input       파일 청킹 깨우기 신호 — 창 번호 없음, 연속으로 끝난 창을 이어서 처리
//   ③ concept           청크 하나 개념 추출
//   ④ generate          묶음 하나 문항 생성
//   ⑤ filter            묶음 하나 필터·공개
public final class GenerationQueues {

    public static final String PREPARE_FILE = "prepare-file";
    public static final String TRANSCRIBE_WINDOW = "transcribe-window";
    public static final String TRANSCRIBE_WINDOW_DLQ = "transcribe-window-dlq";
    public static final String CHUNK_INPUT = "chunk-input";
    public static final String CONCEPT = "concept";
    public static final String GENERATE = "generate";
    public static final String FILTER = "filter";

    private GenerationQueues() {
    }
}
