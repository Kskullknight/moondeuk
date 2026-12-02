package kr.moondeuk.api.review.generation.queue.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow.Status;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 전사 창(DEV-694) — 큐 메시지는 창 ID 만 싣고, 창 PDF 위치·전사 결과·상태는 이 행에 둔다.
// 상태 전이는 PENDING 에서만 일어나 재전달·DLQ 리스너가 겹쳐도 한 번만 이긴다.
class GenerationWindowRepositoryTest extends AbstractPersistenceTest {

    @Autowired
    GenerationWindowRepository repository;

    private static GenerationWindow pending(String id, int index) {
        return GenerationWindow.pending(id, "job-1", "file-1", index, index * 5 + 1, index * 5 + 5,
                "member/m/chunkingfile/p/slice-" + index + ".pdf");
    }

    @Nested
    class 저장과_조회 {

        @Test
        void 저장한_창을_ID_로_그리고_파일의_창_번호_순으로_되찾는다() {
            // given
            repository.insertAll(List.of(pending("w-1", 1), pending("w-0", 0)));

            // when
            GenerationWindow found = repository.findById("w-1").orElseThrow();
            List<GenerationWindow> ofFile = repository.findAllByFile("job-1", "file-1");

            // then
            assertThat(found.status()).isEqualTo(Status.PENDING);
            assertThat(found.pageStart()).isEqualTo(6);
            assertThat(found.pageEnd()).isEqualTo(10);
            assertThat(found.s3Key()).endsWith("slice-1.pdf");
            assertThat(found.text()).isNull();
            assertThat(ofFile).extracting(GenerationWindow::windowIndex).containsExactly(0, 1);
            assertThat(repository.findByIndex("job-1", "file-1", 0)).get().extracting(GenerationWindow::id)
                    .isEqualTo("w-0");
        }

        @Test
        void 같은_창_번호가_이미_있으면_넣지_않고_기존_행을_둔다() {
            // DEV-702: 자르다 멈춘 파일을 다시 자르면 이미 넣은 창은 건너뛴다(uk_generation_window)
            boolean first = repository.insertIfAbsent(pending("w-0", 0));
            boolean again = repository.insertIfAbsent(GenerationWindow.pending("w-0b", "job-1", "file-1", 0, 1, 5,
                    "member/m/chunkingfile/q/slice-0.pdf"));

            assertThat(first).isTrue();
            assertThat(again).isFalse();
            assertThat(repository.findAllByFile("job-1", "file-1")).singleElement()
                    .extracting(GenerationWindow::id, GenerationWindow::s3Key)
                    .containsExactly("w-0", "member/m/chunkingfile/p/slice-0.pdf");
        }

        @Test
        void md_txt_의_원문_창은_처음부터_DONE_이다() {
            // given
            repository.insertAll(List.of(GenerationWindow.done("w-md", "job-1", "file-md", 0, "# 원문")));

            // when
            GenerationWindow found = repository.findById("w-md").orElseThrow();

            // then
            assertThat(found.status()).isEqualTo(Status.DONE);
            assertThat(found.text()).isEqualTo("# 원문");
            assertThat(found.chars()).isEqualTo(4);
            assertThat(found.s3Key()).isNull();
        }
    }

    @Nested
    class 상태_전이 {

        @Test
        void 전사가_끝나면_PENDING_에서_한_번만_DONE_이_된다() {
            // given
            repository.insertAll(List.of(pending("w-0", 0)));

            // when
            boolean first = repository.markDone("w-0", "<<<PAGE 1>>>\n본문", 1200L);
            boolean again = repository.markDone("w-0", "다른 본문", 900L);

            // then
            assertThat(first).isTrue();
            assertThat(again).isFalse();
            GenerationWindow found = repository.findById("w-0").orElseThrow();
            assertThat(found.status()).isEqualTo(Status.DONE);
            assertThat(found.text()).isEqualTo("<<<PAGE 1>>>\n본문");
            assertThat(found.chars()).isEqualTo(15);
            assertThat(found.durationMs()).isEqualTo(1200L);
        }

        @Test
        void 실패는_PENDING_일_때만_기록하고_이미_끝난_창은_건드리지_않는다() {
            // given
            repository.insertAll(List.of(pending("w-0", 0), pending("w-1", 1)));
            repository.markDone("w-1", "본문", 10L);

            // when
            boolean failed = repository.markFailed("w-0", "x".repeat(2000));
            boolean overDone = repository.markFailed("w-1", "DLQ");

            // then
            assertThat(failed).isTrue();
            assertThat(overDone).isFalse();
            GenerationWindow w0 = repository.findById("w-0").orElseThrow();
            assertThat(w0.status()).isEqualTo(Status.FAILED);
            assertThat(w0.errorMessage()).hasSize(1000);
            assertThat(repository.findById("w-1").orElseThrow().status()).isEqualTo(Status.DONE);
        }
    }

    // 전사 창 번갈아 내보내기 — 큐에는 퀴즈 생성 작업마다 정해진 수만 세우고 나머지는 행으로 큐 밖에 둔다
    @Nested
    class 내보내기 {

        @Test
        void 큐에_선_창이_없으면_큐_밖_창을_먼저_잘린_순서로_하나만_세운다() {
            // given
            repository.insertAll(List.of(pending("w-1", 1), pending("w-0", 0), pending("w-2", 2)));

            // when
            List<GenerationWindow> first = repository.release("job-1", 1);
            List<GenerationWindow> again = repository.release("job-1", 1);

            // then — 이미 하나 서 있으면 더 세우지 않는다
            assertThat(first).extracting(GenerationWindow::id).containsExactly("w-0");
            assertThat(again).isEmpty();
            assertThat(repository.findById("w-0").orElseThrow().publishedAt()).isNotNull();
            assertThat(repository.findById("w-1").orElseThrow().publishedAt()).isNull();
        }

        @Test
        void 워커가_창을_꺼내면_다음_창을_세울_자리가_난다() {
            // given
            repository.insertAll(List.of(pending("w-0", 0), pending("w-1", 1)));
            repository.release("job-1", 1);

            // when
            boolean started = repository.markStarted("w-0");
            boolean startedAgain = repository.markStarted("w-0");
            List<GenerationWindow> next = repository.release("job-1", 1);

            // then — 꺼낸 창은 아직 PENDING 이지만 큐에 선 창으로 치지 않는다
            assertThat(started).isTrue();
            assertThat(startedAgain).isFalse();
            assertThat(repository.findById("w-0").orElseThrow().startedAt()).isNotNull();
            assertThat(next).extracting(GenerationWindow::id).containsExactly("w-1");
        }

        @Test
        void 세울_수가_0_이면_큐_밖_창을_전부_세운다() {
            // given
            repository.insertAll(List.of(pending("w-0", 0), pending("w-1", 1), pending("w-2", 2)));

            // when
            List<GenerationWindow> released = repository.release("job-1", 0);

            // then
            assertThat(released).extracting(GenerationWindow::id).containsExactly("w-0", "w-1", "w-2");
            assertThat(repository.release("job-1", 0)).isEmpty();
        }

        @Test
        void 다른_퀴즈_생성_작업의_창은_세지도_세우지도_않는다() {
            // given — job-1 은 창 하나가 큐에 서 있다
            repository.insertAll(List.of(pending("w-0", 0), pending("w-1", 1),
                    GenerationWindow.pending("x-0", "job-2", "file-9", 0, 1, 5, "k")));
            repository.release("job-1", 1);

            // when
            List<GenerationWindow> other = repository.release("job-2", 1);

            // then
            assertThat(other).extracting(GenerationWindow::id).containsExactly("x-0");
            assertThat(repository.findById("w-1").orElseThrow().publishedAt()).isNull();
        }

        @Test
        void 끝난_창과_이미_꺼낸_창은_큐_밖_창이_아니다() {
            // given — w-0 은 구버전이 세운 창(세운 시각 없이 메시지만 큐에 있다)을 워커가 꺼낸 상태
            repository.insertAll(List.of(pending("w-0", 0), pending("w-1", 1)));
            repository.markStarted("w-0");
            repository.markFailed("w-1", "빈 창");

            // when
            List<GenerationWindow> released = repository.release("job-1", 1);

            // then — 꺼낼 때 세운 시각도 함께 채워 다시 세우지 않는다
            assertThat(released).isEmpty();
            assertThat(repository.findById("w-0").orElseThrow().publishedAt()).isNotNull();
            assertThat(repository.jobsWithHeld(1000)).doesNotContain("job-1");
        }

        @Test
        void 큐_밖_창이_남은_퀴즈_생성_작업을_찾는다() {
            // given
            repository.insertAll(List.of(pending("w-0", 0), pending("w-1", 1)));
            repository.release("job-1", 1);

            // when — w-1 이 아직 큐 밖
            List<String> jobs = repository.jobsWithHeld(1000);

            // then
            assertThat(jobs).contains("job-1");
        }
    }
}
