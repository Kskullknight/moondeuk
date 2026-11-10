package kr.moondeuk.api.shared.infrastructure.queue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InMemoryTaskQueueTest {

    private final InMemoryTaskQueue queue = InMemoryTaskQueue.manual();

    @Nested
    class 전달 {

        @Test
        void 발행한_순서대로_한_건씩_전달하고_첫_수신은_횟수_1이다() {
            // given
            List<TaskEnvelope> received = new ArrayList<>();
            queue.register("concept", received::add);
            queue.publish("concept", "a");
            queue.publish("concept", "b");

            // when
            boolean first = queue.deliverNext("concept");
            boolean second = queue.deliverNext("concept");
            boolean third = queue.deliverNext("concept");

            // then
            assertThat(first).isTrue();
            assertThat(second).isTrue();
            assertThat(third).isFalse();
            assertThat(received).extracting(TaskEnvelope::body).containsExactly("a", "b");
            assertThat(received).extracting(TaskEnvelope::receiveCount).containsExactly(1, 1);
            assertThat(received).extracting(TaskEnvelope::queue).containsOnly("concept");
            assertThat(received.get(0).messageId()).isNotEqualTo(received.get(1).messageId());
        }

        @Test
        void drain_은_처리_중에_같은_큐로_새로_발행된_메시지까지_비운다() {
            // given
            List<String> bodies = new ArrayList<>();
            queue.register("chunk-input", envelope -> {
                bodies.add(envelope.body());
                if (envelope.body().equals("1")) {
                    queue.publish("chunk-input", "2");
                }
            });
            queue.publish("chunk-input", "1");

            // when
            int handled = queue.drain("chunk-input");

            // then
            assertThat(handled).isEqualTo(2);
            assertThat(bodies).containsExactly("1", "2");
            assertThat(queue.pending("chunk-input")).isEmpty();
        }

        @Test
        void drain_은_다른_큐의_메시지를_건드리지_않는다() {
            // given
            queue.register("generate", envelope -> queue.publish("filter", envelope.body()));
            queue.register("filter", envelope -> { });
            queue.publish("generate", "batch-1");

            // when
            queue.drain("generate");

            // then
            assertThat(queue.pending("filter")).containsExactly("batch-1");
            assertThat(queue.published("filter")).isEqualTo(1);
        }

        @Test
        void 핸들러가_등록되지_않은_큐는_전달할_수_없다() {
            // given
            queue.publish("prepare-file", "file-1");

            // when & then
            assertThatThrownBy(() -> queue.deliverNext("prepare-file"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("prepare-file");
        }
    }

    @Nested
    class 비우기 {

        @Test
        void clear_는_쌓인_메시지와_DLQ_기록을_지우고_핸들러는_남긴다() {
            // given — 공유 컨텍스트에서 앞 테스트가 남긴 메시지를 다음 테스트가 처리하지 않게
            List<String> bodies = new ArrayList<>();
            queue.register("concept", envelope -> bodies.add(envelope.body()));
            queue.publish("concept", "남은 메시지");

            // when
            queue.clear();
            queue.publish("concept", "새 메시지");
            queue.drain("concept");

            // then
            assertThat(bodies).containsExactly("새 메시지");
            assertThat(queue.deadLetters("concept")).isEmpty();
        }
    }

    @Nested
    class 적체 {

        @Test
        void 아직_전달하지_않은_메시지_수를_큐별로_돌려준다() {
            // given
            queue.register("transcribe-window", envelope -> { });
            queue.publish("transcribe-window", "w1");
            queue.publish("transcribe-window", "w2");
            queue.publish("concept", "c1");
            queue.deliverNext("transcribe-window");

            // when & then
            assertThat(queue.backlog("transcribe-window")).isEqualTo(1);
            assertThat(queue.backlog("concept")).isEqualTo(1);
            assertThat(queue.backlog("filter")).isZero();
        }
    }

    @Nested
    class 실패와_재전달 {

        @Test
        void 핸들러가_던지면_예외를_전파하고_메시지는_수신_횟수를_올려_큐_뒤로_돌아간다() {
            // given
            List<TaskEnvelope> received = new ArrayList<>();
            queue.register("transcribe-window", envelope -> {
                received.add(envelope);
                if (envelope.body().equals("w1") && envelope.receiveCount() == 1) {
                    throw new IllegalStateException("일시 오류");
                }
            });
            queue.publish("transcribe-window", "w1");
            queue.publish("transcribe-window", "w2");

            // when & then
            assertThatThrownBy(() -> queue.deliverNext("transcribe-window"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("일시 오류");
            assertThat(queue.pending("transcribe-window")).containsExactly("w2", "w1");

            queue.drain("transcribe-window");
            assertThat(received).extracting(TaskEnvelope::body).containsExactly("w1", "w2", "w1");
            assertThat(received).extracting(TaskEnvelope::receiveCount).containsExactly(1, 1, 2);
            assertThat(received.get(2).messageId()).isEqualTo(received.get(0).messageId());
        }

        @Test
        void 최대_수신_횟수에_닿도록_실패하면_DLQ_로_옮긴다() {
            // given
            queue.register("filter", envelope -> {
                throw new IllegalStateException("영구 오류");
            });
            queue.publish("filter", "batch-9");

            // when
            for (int attempt = 0; attempt < InMemoryTaskQueue.DEFAULT_MAX_RECEIVE; attempt++) {
                assertThatThrownBy(() -> queue.deliverNext("filter")).isInstanceOf(IllegalStateException.class);
            }

            // then
            assertThat(queue.pending("filter")).isEmpty();
            assertThat(queue.deadLetters("filter")).containsExactly("batch-9");
        }

        @Test
        void redeliverLast_는_마지막으로_처리한_메시지를_같은_ID_와_다음_수신_횟수로_다시_전달한다() {
            // given
            List<TaskEnvelope> received = new ArrayList<>();
            queue.register("filter", received::add);
            queue.publish("filter", "batch-1");
            queue.drain("filter");

            // when
            queue.redeliverLast("filter");

            // then
            assertThat(received).hasSize(2);
            assertThat(received.get(1).body()).isEqualTo("batch-1");
            assertThat(received.get(1).messageId()).isEqualTo(received.get(0).messageId());
            assertThat(received.get(1).receiveCount()).isEqualTo(2);
        }

        @Test
        void 처리한_메시지가_없으면_redeliverLast_는_실패한다() {
            // given
            queue.register("filter", envelope -> { });

            // when & then
            assertThatThrownBy(() -> queue.redeliverLast("filter")).isInstanceOf(IllegalStateException.class);
        }
    }

    // 로컬 실행용 자동 처리(DEV-694) — 발행하면 바로 핸들러를 부르고, 실패하면 수신 횟수를 올려 다시, 최대 수신을 넘기면
    // DLQ(<큐>-dlq 핸들러가 있으면 그쪽으로). SQS 없이 로컬에서 큐 경로를 끝까지 돌린다. 실행기는 테스트에서 호출 스레드
    @Nested
    class 자동_처리 {

        private final InMemoryTaskQueue auto = InMemoryTaskQueue.autoDispatch(Runnable::run, java.time.Duration.ZERO);

        @Test
        void 발행하면_바로_핸들러가_처리하고_쌓이지_않는다() {
            // given
            List<TaskEnvelope> received = new ArrayList<>();
            auto.register("concept", received::add);

            // when
            auto.publish("concept", "a");

            // then
            assertThat(received).extracting(TaskEnvelope::body, TaskEnvelope::receiveCount)
                    .containsExactly(org.assertj.core.api.Assertions.tuple("a", 1));
            assertThat(auto.pending("concept")).isEmpty();
        }

        @Test
        void 실패하면_수신_횟수를_올려_다시_처리한다() {
            // given
            List<Integer> counts = new ArrayList<>();
            auto.register("concept", envelope -> {
                counts.add(envelope.receiveCount());
                if (envelope.receiveCount() < 2) {
                    throw new IllegalStateException("일시 오류");
                }
            });

            // when
            auto.publish("concept", "a");

            // then
            assertThat(counts).containsExactly(1, 2);
            assertThat(auto.deadLetters("concept")).isEmpty();
        }

        @Test
        void 최대_수신을_넘기면_DLQ_핸들러로_넘긴다() {
            // given
            List<String> dead = new ArrayList<>();
            auto.register("transcribe-window", envelope -> {
                throw new IllegalStateException("영구 오류");
            });
            auto.register("transcribe-window-dlq", envelope -> dead.add(envelope.body()));

            // when
            auto.publish("transcribe-window", "w-0");

            // then
            assertThat(auto.deadLetters("transcribe-window")).containsExactly("w-0");
            assertThat(dead).containsExactly("w-0");
        }

        @Test
        void 핸들러가_없는_큐는_쌓아_둔다() {
            // when
            auto.publish("prepare-file", "f-1");

            // then
            assertThat(auto.pending("prepare-file")).containsExactly("f-1");
        }
    }
}
