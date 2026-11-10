package kr.moondeuk.api.review.generation.application;

import java.util.List;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.queue.application.QueueJobLauncher;
import kr.moondeuk.api.review.generation.queue.application.QueueLaunchPolicy;
import kr.moondeuk.api.review.quiz.domain.QuizFolderPurpose;

// 생성 잡 발사(DEV-694) — ReviewService 가 과금·잡 저장을 끝낸 잡을 넘긴다. 큐 경로 정책이 켜져 있으면 큐 런처(폴더 선생성·파일 준비
// 메시지), 아니면 기존 @Async 체인(QuizGenerationService.generateAsync).
// 리그 잡(훅이 LEAGUE 로 답하는 잡)은 큐 정책과 관계없이 기존 경로로 보낸다 — 큐 경로는 리그 문제집(LEAGUE 폴더 선생성·복습 카드·
// 푸시 생략·훅 통지)을 아직 모른다. 큐 경로 리그 지원은 후속.
@Component
public class GenerationLauncher {

    private final QuizGenerationService asyncGeneration;
    private final QueueJobLauncher queueLauncher;
    private final QueueLaunchPolicy policy;
    private final List<QuizGenerationHook> hooks;

    public GenerationLauncher(QuizGenerationService asyncGeneration, QueueJobLauncher queueLauncher,
                              QueueLaunchPolicy policy, List<QuizGenerationHook> hooks) {
        this.asyncGeneration = asyncGeneration;
        this.queueLauncher = queueLauncher;
        this.policy = policy;
        this.hooks = hooks;
    }

    public void launch(String jobId) {
        if (policy.useQueue() && !isLeagueJob(jobId)) {
            queueLauncher.start(jobId);
        } else {
            asyncGeneration.generateAsync(jobId);
        }
    }

    private boolean isLeagueJob(String jobId) {
        return hooks.stream().anyMatch(hook -> hook.folderPurpose(jobId) == QuizFolderPurpose.LEAGUE);
    }
}
