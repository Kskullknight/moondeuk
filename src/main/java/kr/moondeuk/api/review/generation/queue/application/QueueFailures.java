package kr.moondeuk.api.review.generation.queue.application;

import java.sql.SQLTransientException;
import java.util.Set;

import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;

import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.exception.S3DownloadException;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.shared.infrastructure.queue.TransientTaskException;
import lombok.extern.slf4j.Slf4j;

// 큐 워커 실패 분류(DEV-694·DEV-705). 세 갈래:
//   콘텐츠 영구 — 빈 자료·파싱 불가·한도 초과 등 다시 해도 같은 결과. 첫 수신부터 단위를 실패로 기록하고 ACK 한다(재전달 낭비 방지).
//   인프라 일시 — DB 커넥션·트랜잭션 시작·질의 타임아웃, 벤더 429/5xx·연결 오류·타임아웃, S3 읽기. 마지막 수신에도 던진다 —
//     TransientTaskException 으로 감싸 던져 러너가 실패 백오프(30초×수신 횟수)를 하지 않고 큐 가시성(수 분) 그대로 재전달하게 한다 — 2분 흔들림에 3회를 다 쓰지 않게.
//     SQS redrive 가 DLQ 로 옮기고(운영자가 redrive 가능), 단위는 PENDING 으로 남아 정체 감시가 다시 낸다. 영구 실패로 기록하면
//     "잡은 성공인데 그 단위의 문항만 빠지는" 조용한 누락이 된다(벤더 10분 장애 = 진행 중 단위 전부 누락).
//   그 외 — 알 수 없는 오류·응답 파싱. 던져서 재전달받되 마지막 수신이면 영구로 다룬다(DLQ 로 카운터가 멈추지 않게).
// 사유 코드는 기존 경로와 같은 QuizGenerationFailureCode.from, 벤더 일시 판정은 GenerationRetry 와 같은 기준을 쓴다.
// 영구로 판정하는 지점이 ERROR 한 건을 남긴다 — 워커 로그는 WARN 이라 Sentry(minimum-event-level=error)에 잡히는 단위 실패 신호는 이것뿐.
@Slf4j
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

    // GenerationRetry 의 재시도 사유 중 인프라로 보는 것 — json_parse(응답 파싱)는 벤더 출력 문제라 제외
    private static final Set<String> INFRASTRUCTURE_REASONS = Set.of("throttle", "server_error", "client_error");

    private QueueFailures() {
    }

    public static boolean isPermanent(Throwable failure, TaskEnvelope envelope, int maxReceive) {
        if (isInfrastructure(failure)) {
            return false;
        }
        boolean permanent = PERMANENT.contains(QuizGenerationFailureCode.from(failure))
                || envelope.receiveCount() >= maxReceive;
        if (permanent) {
            QueueMessage message = QueueMessage.fromJson(envelope.body());
            log.error("큐 단위 영구 실패 — 실패로 기록하고 ACK [queue={}, receive={}/{}, job={}, file={}, unit={}, code={}]",
                    envelope.queue(), envelope.receiveCount(), maxReceive, message.jobId(), message.fileId(),
                    message.unitId(), QuizGenerationFailureCode.from(failure), failure);
        }
        return permanent;
    }

    // 재전달할 때 던질 예외 — 인프라 일시 오류면 TransientTaskException 으로 감싸(러너는 가시성을 줄이지 않는다), 그 외는 그대로(30초×수신 횟수 백오프)
    public static RuntimeException retryLater(RuntimeException failure) {
        if (failure instanceof TransientTaskException || !isInfrastructure(failure)) {
            return failure;
        }
        return new TransientTaskException("일시 오류 — 가시성 만료 뒤 재전달: " + failure.getMessage(), failure);
    }

    // 인프라 일시 오류 — 원인 체인 어디에 있어도(워커가 IllegalStateException 으로 감싸는 경우) 인프라로 본다
    static boolean isInfrastructure(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof S3DownloadException
                    || t instanceof CannotGetJdbcConnectionException
                    || t instanceof CannotCreateTransactionException
                    || t instanceof TransientDataAccessException
                    || t instanceof DataAccessResourceFailureException
                    || t instanceof SQLTransientException) {
                return true;
            }
            if (t instanceof RuntimeException e) {
                String reason = GenerationRetry.retryReason(e);
                if (reason != null && INFRASTRUCTURE_REASONS.contains(reason)) {
                    return true;
                }
            }
        }
        return GenerationRetry.isTimeout(failure);
    }
}
