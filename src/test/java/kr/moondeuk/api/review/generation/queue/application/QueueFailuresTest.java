package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.SocketTimeoutException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.client.ResourceAccessException;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.InvalidQuizChoicesException;
import kr.moondeuk.api.review.generation.exception.OpenAiApiException;
import kr.moondeuk.api.review.generation.exception.OpenRouterApiException;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.exception.S3DownloadException;
import kr.moondeuk.api.review.generation.exception.TranscriptionEmptyException;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.shared.infrastructure.queue.TransientTaskException;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;

// 큐 워커 실패 분류(DEV-694·DEV-705) — 세 갈래.
//   콘텐츠 영구(파싱·빈 자료·한도 초과 등 다시 해도 같은 결과): 첫 수신부터 단위 실패로 기록하고 ACK.
//   인프라 일시(DB 커넥션·벤더 429/5xx·연결 오류·타임아웃·S3 읽기): 마지막 수신에도 던진다 — SQS redrive 로 DLQ 에 가고
//     단위는 PENDING 으로 남아 정체 감시가 다시 내며, 운영자가 DLQ 를 redrive 할 수 있다. 영구 실패로 기록하면 잡은 성공인데 문항만 빠진다.
//   그 외(알 수 없는 오류·응답 파싱): 던져서 재전달받되 마지막 수신이면 영구로 다룬다.
// 영구 실패로 판정되는 지점이 ERROR 한 건을 남긴다 — Sentry(minimum-event-level=error)에 잡히는 유일한 단위 실패 신호.
class QueueFailuresTest {

    private static final int MAX_RECEIVE = 3;

    private static TaskEnvelope received(int count) {
        return new TaskEnvelope("concept", "m-1", new QueueMessage("job-1", "file-1", "ch-1").toJson(), count);
    }

    private static TaskEnvelope last() {
        return received(MAX_RECEIVE);
    }

    private static boolean permanent(Throwable failure, TaskEnvelope envelope) {
        return QueueFailures.isPermanent(failure, envelope, MAX_RECEIVE);
    }

    private static AwsServiceException aws(int status, String code) {
        return AwsServiceException.builder().statusCode(status)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).errorMessage(code).build()).build();
    }

    @Nested
    class 콘텐츠_영구_오류 {

        @Test
        void 원문이_없거나_비었거나_PDF_를_처리할_수_없으면_첫_수신부터_영구다() {
            assertThat(permanent(new ContentNotFoundException("f"), received(1))).isTrue();
            assertThat(permanent(new EmptyQuizSourceException(), received(1))).isTrue();
            assertThat(permanent(new TranscriptionEmptyException(), received(1))).isTrue();
            assertThat(permanent(new PdfProcessingException("한도 초과"), received(1))).isTrue();
            assertThat(permanent(new InvalidQuizChoicesException(), received(1))).isTrue();
        }
    }

    @Nested
    class 재전달_신호 {

        @Test
        void 인프라_일시_오류는_TransientTaskException_으로_감싸_러너가_가시성을_줄이지_않게_한다() {
            // given
            OpenAiApiException throttle = new OpenAiApiException("rate_limit", 429, null);
            CannotGetJdbcConnectionException noConnection = new CannotGetJdbcConnectionException("pool exhausted");

            // when
            RuntimeException fromThrottle = QueueFailures.retryLater(throttle);
            RuntimeException fromDb = QueueFailures.retryLater(new IllegalStateException("감쌈", noConnection));

            // then
            assertThat(fromThrottle).isInstanceOf(TransientTaskException.class).hasCause(throttle);
            assertThat(fromDb).isInstanceOf(TransientTaskException.class).hasCauseInstanceOf(IllegalStateException.class);
        }

        @Test
        void 그_외_오류는_그대로_던져_짧은_백오프로_재전달된다() {
            // given
            IllegalStateException unknown = new IllegalStateException("알 수 없는 오류");
            TransientTaskException already = new TransientTaskException("이미 감쌈", unknown);

            // when & then
            assertThat(QueueFailures.retryLater(unknown)).isSameAs(unknown);
            assertThat(QueueFailures.retryLater(already)).isSameAs(already);
        }
    }

    @Nested
    class 인프라_일시_오류 {

        @Test
        void 벤더_스로틀과_5xx_는_마지막_수신에도_던져_DLQ_로_보낸다() {
            assertThat(permanent(new OpenAiApiException("rate_limit", 429, null), last())).isFalse();
            assertThat(permanent(new OpenAiApiException("server_error", 503, null), last())).isFalse();
            assertThat(permanent(new OpenRouterApiException("rate_limit", 429, null), last())).isFalse();
            assertThat(permanent(new OpenRouterApiException("upstream", 502, null), last())).isFalse();
            assertThat(permanent(new BedrockApiException("ThrottlingException", 429, aws(429, "ThrottlingException")),
                    last())).isFalse();
            assertThat(permanent(new BedrockApiException("ServiceUnavailable", 503, aws(503, "ServiceUnavailable")),
                    last())).isFalse();
        }

        @Test
        void 벤더_연결_오류와_타임아웃은_마지막_수신에도_던진다() {
            assertThat(permanent(new OpenAiApiException(new ResourceAccessException("connection reset")), last()))
                    .isFalse();
            assertThat(permanent(new OpenAiApiException(new ResourceAccessException("read timed out",
                    new SocketTimeoutException("Read timed out"))), last())).isFalse();
            assertThat(permanent(new OpenRouterApiException(new ResourceAccessException("read timed out",
                    new SocketTimeoutException("Read timed out"))), last())).isFalse();
        }

        @Test
        void DB_커넥션_트랜잭션_시작_질의_타임아웃은_마지막_수신에도_던진다() {
            assertThat(permanent(new CannotGetJdbcConnectionException("풀 대기 초과"), last())).isFalse();
            assertThat(permanent(new CannotCreateTransactionException("Could not open JPA EntityManager",
                    new java.sql.SQLTransientConnectionException("HikariPool-1 - Connection is not available")),
                    last())).isFalse();
            assertThat(permanent(new QueryTimeoutException("statement timeout"), last())).isFalse();
        }

        @Test
        void 저장소_읽기_실패는_마지막_수신에도_던진다() {
            assertThat(permanent(new S3DownloadException(new RuntimeException("timeout")), received(1))).isFalse();
            assertThat(permanent(new S3DownloadException(new RuntimeException("timeout")), last())).isFalse();
        }

        @Test
        void 원인_체인_안쪽의_인프라_오류도_인프라로_본다() {
            RuntimeException wrapped = new IllegalStateException("청킹 실패",
                    new CannotGetJdbcConnectionException("풀 대기 초과"));

            assertThat(permanent(wrapped, last())).isFalse();
        }
    }

    @Nested
    class 그_외_오류 {

        @Test
        void 알_수_없는_오류와_응답_파싱_실패는_재전달하되_마지막_수신이면_영구로_다룬다() {
            assertThat(permanent(new IllegalStateException("모름"), received(2))).isFalse();
            assertThat(permanent(new IllegalStateException("모름"), last())).isTrue();
            assertThat(permanent(new QuizJsonParseException(new RuntimeException("bad json")), received(2))).isFalse();
            assertThat(permanent(new QuizJsonParseException(new RuntimeException("bad json")), last())).isTrue();
        }

        @Test
        void 벤더_4xx_는_인프라가_아니라_마지막_수신이면_영구다() {
            assertThat(permanent(new OpenAiApiException("invalid_request", 400, null), received(2))).isFalse();
            assertThat(permanent(new OpenAiApiException("invalid_request", 400, null), last())).isTrue();
            assertThat(permanent(new BedrockApiException("ValidationException", 400, aws(400, "ValidationException")),
                    last())).isTrue();
        }
    }

    @Nested
    class 영구_실패_로그 {

        private final Logger logger = (Logger) LoggerFactory.getLogger(QueueFailures.class);
        private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

        @BeforeEach
        void attach() {
            logs.start();
            logger.addAppender(logs);
            MDC.put("jobId", "job-1");
        }

        @AfterEach
        void detach() {
            logger.detachAppender(logs);
            MDC.clear();
        }

        @Test
        void 영구_실패로_판정되면_잡_파일_단위_ID_를_담은_ERROR_한_건을_남긴다() {
            // when
            boolean permanent = permanent(new IllegalStateException("모름"), last());

            // then
            assertThat(permanent).isTrue();
            assertThat(logs.list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                assertThat(event.getFormattedMessage()).contains("job-1").contains("file-1").contains("ch-1")
                        .contains("concept");
                assertThat(event.getThrowableProxy()).isNotNull();
            });
        }

        @Test
        void 재전달하거나_DLQ_로_보내는_판정은_ERROR_를_남기지_않는다() {
            // when
            permanent(new IllegalStateException("모름"), received(1));
            permanent(new OpenAiApiException("rate_limit", 429, null), last());

            // then
            assertThat(logs.list).noneMatch(event -> event.getLevel() == Level.ERROR);
        }
    }
}
