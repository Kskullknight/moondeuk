package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.exception.S3DownloadException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.exception.TranscriptionEmptyException;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;

// 큐 워커 실패 분류(DEV-694) — 일시 오류는 던져서 재전달받고, 영구 오류(다시 해도 같은 결과)는 단위 실패로 기록하고 ACK 한다.
// 일시 오류도 마지막 수신이면 영구로 다룬다(DLQ 로 빠져 카운터가 멈추지 않게).
class QueueFailuresTest {

    private static TaskEnvelope received(int count) {
        return new TaskEnvelope("concept", "m-1", "{}", count);
    }

    @Nested
    class 영구_오류 {

        @Test
        void 원문이_없거나_비었거나_PDF_를_처리할_수_없으면_영구다() {
            assertThat(QueueFailures.isPermanent(new ContentNotFoundException("f"), received(1), 3)).isTrue();
            assertThat(QueueFailures.isPermanent(new EmptyQuizSourceException(), received(1), 3)).isTrue();
            assertThat(QueueFailures.isPermanent(new TranscriptionEmptyException(), received(1), 3)).isTrue();
            assertThat(QueueFailures.isPermanent(new PdfProcessingException("한도 초과"), received(1), 3)).isTrue();
        }
    }

    @Nested
    class 일시_오류 {

        @Test
        void 저장소_읽기_실패나_알_수_없는_오류는_재전달한다() {
            assertThat(QueueFailures.isPermanent(new S3DownloadException(new RuntimeException("timeout")), received(1), 3))
                    .isFalse();
            assertThat(QueueFailures.isPermanent(new IllegalStateException("모름"), received(2), 3)).isFalse();
        }

        @Test
        void 마지막_수신이면_일시_오류도_영구로_다룬다() {
            assertThat(QueueFailures.isPermanent(new IllegalStateException("모름"), received(3), 3)).isTrue();
        }
    }
}
