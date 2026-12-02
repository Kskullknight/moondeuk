package kr.moondeuk.api.review.generation.queue.domain;

import java.time.Instant;

// 큐 경로의 전사 창 하나(DEV-694, generation_window). PDF 계열은 슬라이싱이 만든 창 PDF(s3Key)를 PENDING 으로 두고
// 전사 워커가 DONE(본문) 또는 FAILED(빈 창 취급)로 바꾼다. md·txt 는 원문 전체가 창 0 하나이고 처음부터 DONE 이다.
// windowIndex 는 파일 안 0-base 번호이자 청킹 도착 순서다.
// publishedAt 은 transcribe-window 큐에 세운 시각(없으면 큐 밖에서 차례를 기다리는 창), startedAt 은 워커가 처음 꺼낸 시각이다.
public record GenerationWindow(
        String id,
        String jobId,
        String fileId,
        int windowIndex,
        Integer pageStart,
        Integer pageEnd,
        String s3Key,
        Status status,
        String text,
        Integer chars,
        Long durationMs,
        String errorMessage,
        Instant publishedAt,
        Instant startedAt) {

    public enum Status { PENDING, DONE, FAILED }

    public static GenerationWindow pending(String id, String jobId, String fileId, int windowIndex,
                                           int pageStart, int pageEnd, String s3Key) {
        return new GenerationWindow(id, jobId, fileId, windowIndex, pageStart, pageEnd, s3Key, Status.PENDING,
                null, null, null, null, null, null);
    }

    public static GenerationWindow done(String id, String jobId, String fileId, int windowIndex, String text) {
        return new GenerationWindow(id, jobId, fileId, windowIndex, null, null, null, Status.DONE, text,
                text.length(), null, null, null, null);
    }

    // 청킹이 소비할 수 있는 창 — DONE 은 본문, FAILED 는 빈 창으로 흘린다
    public boolean finished() {
        return status == Status.DONE || status == Status.FAILED;
    }
}
