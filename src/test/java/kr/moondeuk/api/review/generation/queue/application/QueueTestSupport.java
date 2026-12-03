package kr.moondeuk.api.review.generation.queue.application;

import kr.moondeuk.api.review.generation.application.GenerationModels;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.review.generation.application.staged.ConceptStage;
import kr.moondeuk.api.review.generation.application.staged.FilterStage;
import kr.moondeuk.api.review.generation.application.staged.GenerateStage;
import kr.moondeuk.api.review.generation.application.staged.RouteStage;
import kr.moondeuk.api.review.generation.application.staged.StagedChunkRunner;
import kr.moondeuk.api.review.generation.application.staged.StagedSettings;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.StagedPromptsSupport;
import kr.moondeuk.api.support.TrackPromptsSupport;

// 큐 워커 테스트 공용(DEV-694) — 운영 STAGED 기본값의 설정. 전사 모델 "transcribe-model", 생성 모델 "gen-model".
final class QueueTestSupport {

    static final String TRANSCRIBE_MODEL = "transcribe-model";
    static final String GENERATION_MODEL = "gen-model";

    private QueueTestSupport() {
    }

    static StagedSettings settings() {
        return settings(false);
    }

    static StagedSettings settings(boolean routerEnabled) {
        return new StagedSettings(StagedPromptsSupport.realDefaults(), TrackPromptsSupport.realDefaults(),
                new GenerationModels(GENERATION_MODEL, "title-model"), TRANSCRIBE_MODEL, routerEnabled, 0, 0);
    }

    // 단계 호출을 가짜 LLM 으로 — 묶음을 호출 스레드에서 차례로, 빈 개념 다시 채우기 없음
    static StagedLlm stages(FakeLlmClient llmClient) {
        LlmConcurrencyLimiter limiter = new LlmConcurrencyLimiter(8);
        ConceptStage concept = new ConceptStage(llmClient, limiter);
        RouteStage route = new RouteStage(llmClient, limiter, new SimpleMeterRegistry());
        StagedChunkRunner runner = new StagedChunkRunner(concept, new GenerateStage(llmClient, limiter),
                new FilterStage(llmClient, limiter), route);
        return new StagedLlm(concept, route, runner);
    }

    // 번갈아 내보내기 — inLine 은 퀴즈 생성 작업마다 큐에 세워 둘 메시지 수. 0 이면 만드는 대로 전부 세운다(예전 방식)
    static FairReleaser releaser(kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository repository,
                                 kr.moondeuk.api.shared.infrastructure.queue.TaskQueue queue, int inLine) {
        return new FairReleaser(repository, queue, new QueueMetrics(new SimpleMeterRegistry()), inLine);
    }

    record StagedLlm(ConceptStage concept, RouteStage route, StagedChunkRunner runner) {
    }

    static void respond(FakeLlmClient llmClient, String schema, String... jsons) {
        llmClient.structuredResponses.put(schema, new java.util.ArrayDeque<>(java.util.List.of(jsons)));
    }
}
