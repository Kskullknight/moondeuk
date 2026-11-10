package kr.moondeuk.api.review.generation.queue.application;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 큐 메시지 포맷(DEV-705) — 구·신 태스크가 같은 큐를 함께 소비하는 배포 구간에서 메시지가 깨지지 않아야 한다.
// 규칙: 필드는 "추가만" 한다(모르는 필드는 무시), 모양이 바뀌면 version 을 올린다(모르는 버전은 새 태스크에 넘긴다).
class QueueMessageTest {

    @Nested
    class 직렬화 {

        @Test
        void 현재_버전_번호를_실어_보낸다() {
            // given
            QueueMessage message = new QueueMessage("job-1", "file-1", "u-1");

            // when
            String json = message.toJson();

            // then
            assertThat(json).contains("\"version\":" + QueueMessage.VERSION);
            assertThat(QueueMessage.fromJson(json)).isEqualTo(message);
            assertThat(QueueMessage.fromJson(json).version()).isEqualTo(QueueMessage.VERSION);
        }
    }

    @Nested
    class 호환 {

        @Test
        void version_이_없는_옛_메시지는_1_로_간주한다() {
            // given — DEV-705 이전 태스크가 발행해 큐에 남아 있는 메시지
            String legacy = "{\"jobId\":\"job-1\",\"fileId\":\"file-1\",\"unitId\":\"u-1\"}";

            // when
            QueueMessage message = QueueMessage.fromJson(legacy);

            // then
            assertThat(message.version()).isEqualTo(1);
            assertThat(message.supported()).isTrue();
            assertThat(message).isEqualTo(new QueueMessage("job-1", "file-1", "u-1"));
        }

        @Test
        void 모르는_필드는_무시한다() {
            // given — 다음 릴리스가 필드를 추가해 발행한 메시지를 이번 릴리스가 받는 경우
            String newer = "{\"jobId\":\"job-1\",\"fileId\":\"file-1\",\"unitId\":null,\"version\":1,\"traceparent\":\"00-ab\"}";

            // when
            QueueMessage message = QueueMessage.fromJson(newer);

            // then
            assertThat(message).isEqualTo(QueueMessage.ofFile("job-1", "file-1"));
        }

        @Test
        void 더_큰_버전은_읽을_수는_있지만_처리_가능으로_보지_않는다() {
            // given
            String future = "{\"jobId\":\"job-1\",\"fileId\":\"file-1\",\"unitId\":\"u-1\",\"version\":" + (QueueMessage.VERSION + 1) + "}";

            // when
            QueueMessage message = QueueMessage.fromJson(future);

            // then
            assertThat(message.version()).isEqualTo(QueueMessage.VERSION + 1);
            assertThat(message.supported()).isFalse();
        }

        @Test
        void 깨진_JSON_은_읽을_수_없다고_던진다() {
            // when & then
            assertThatThrownBy(() -> QueueMessage.fromJson("{not json"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("큐 메시지를 읽을 수 없음");
        }
    }
}
