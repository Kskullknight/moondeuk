package kr.moondeuk.api.review.generation.queue.application;

import java.util.Set;

import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.exception.S3DownloadException;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;

// 큐 워커 실패 분류(DEV-694). 영구 = 다시 해도 같은 결과 — 단위를 실패로 기록하고 ACK 한다(재전달 낭비·DLQ 로 카운터가 멈추는 것 방지).
// 일시 = 벤더 오류·응답 파싱·S3 읽기·알 수 없는 오류 — 던져서 재전달받는다. 단 마지막 수신이면 일시 오류도 영구로 다룬다.
// 사유 코드는 기존 경로와 같은 QuizGenerationFailureCode.from 을 쓴다.
public final class QueueFailures {

    private static final Set<QuizGenerationFailureCode> PERMANENT = Set.of(
            QuizGenerationFailureCode.EMPTY_CONTENT,
            QuizGenerationFailureCode.NOT_QUIZZABLE_SOURCE,
            QuizGenerationFailureCode.CONCEPT_EXTRACTION_EMPTY,
            QuizGenerationFailureCode.TRANSCRIPTION_EMPTY,
            QuizGenerationFailureCode.PDF_PARSE_FAILED,
            QuizGenerationFailureCode.PDF_PROCESSING_FAILED,
            QuizGenerationFailureCode.SOURCE_UNAVAILABLE,
            QuizGenerationFailureCode.INVALID_CHOICES);

    private QueueFailures() {
    }

    public static boolean isPermanent(Throwable failure, TaskEnvelope envelope, int maxReceive) {
        if (envelope.receiveCount() >= maxReceive) {
            return true;
        }
        if (failure instanceof S3DownloadException) {
            return false;
        }
        return PERMANENT.contains(QuizGenerationFailureCode.from(failure));
    }
}
