package kr.moondeuk.api.review.generation.application;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.queue.application.QueueJobLauncher;
import kr.moondeuk.api.review.generation.queue.application.QueueLaunchPolicy;
import kr.moondeuk.api.review.quiz.domain.QuizFolderPurpose;

// 생성 잡 발사(DEV-694) — 과금·잡 저장이 끝난 잡을 큐 경로 정책에 따라 큐 런처 또는 기존 @Async 경로로 보낸다.
class GenerationLauncherTest {

    private final QuizGenerationService async = mock(QuizGenerationService.class);
    private final QueueJobLauncher queue = mock(QueueJobLauncher.class);
    private final QueueLaunchPolicy policy = mock(QueueLaunchPolicy.class);
    private final QuizGenerationHook hook = mock(QuizGenerationHook.class);
    private final GenerationLauncher launcher = new GenerationLauncher(async, queue, policy, List.of(hook));

    @Test
    void 큐_경로면_큐_런처로_시작한다() {
        // given
        when(policy.useQueue()).thenReturn(true);

        // when
        launcher.launch("job-1");

        // then
        verify(queue).start("job-1");
        verify(async, never()).generateAsync("job-1");
    }

    @Test
    void 아니면_기존_비동기_경로로_보낸다() {
        // given
        when(policy.useQueue()).thenReturn(false);

        // when
        launcher.launch("job-1");

        // then
        verify(async).generateAsync("job-1");
        verify(queue, never()).start("job-1");
    }

    @Test
    void 리그_잡은_큐_경로가_켜져_있어도_기존_비동기_경로로_보낸다() {
        // given — 큐 경로는 리그 문제집(LEAGUE 폴더·카드 생략·훅 통지)을 아직 모른다
        when(policy.useQueue()).thenReturn(true);
        when(hook.folderPurpose("job-league")).thenReturn(QuizFolderPurpose.LEAGUE);

        // when
        launcher.launch("job-league");

        // then
        verify(async).generateAsync("job-league");
        verify(queue, never()).start("job-league");
    }
}
