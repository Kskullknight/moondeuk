package kr.moondeuk.api.review.generation.application.staged;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.GenerationModels;
import kr.moondeuk.api.review.generation.domain.sentence.IncrementalBoundaryDetector;

// 단계 경로 설정(DEV-694) — 큐 워커들이 공유하는 옵션·프롬프트·모델·트랙 라우팅과 증분 청킹 판정기.
// StagedQuizGenerator(기존 @Async 경로)와 같은 규칙으로 만든다: 옵션은 2026-10-16 실험 기본값, 전사는 운영 전사 모델,
// 개념·생성·필터·라우트는 운영 생성 모델(DEV-596), 트랙 라우터는 프로퍼티로 켤 때만.
// 청킹만 다르다 — 백분위(전역) 판정 대신 창이 올 때마다 판정하는 streaming(DEV-693): STAGED 청크 상한·하한·창 크기에 tau(0 이면 끔)·
// 판정 글자 수(0 이면 상한과 같음)를 더한다.
@Component
public class StagedSettings {

    private final StagedOptions options;
    private final StagedPrompts prompts;
    private final StagedModels models;
    private final TrackRouting routing;
    private final IncrementalBoundaryDetector chunkDetector;

    public StagedSettings(StagedPromptDefaults promptDefaults,
                          TrackPromptDefaults trackPromptDefaults,
                          GenerationModels generationModels,
                          @Value("${app.review.generation.pdf.transcribe.model-id}") String transcribeModelId,
                          @Value("${app.review.generation.staged.router.enabled:false}") boolean routerEnabled,
                          @Value("${app.review.generation.queue.chunking.tau:0}") double tau,
                          @Value("${app.review.generation.queue.chunking.decide-chars:0}") int decideChars) {
        this.options = StagedOptions.defaults();
        this.prompts = promptDefaults.defaults();
        this.models = new StagedModels(null, null, null, null).resolve(transcribeModelId, generationModels.generation());
        this.routing = routerEnabled ? TrackRouting.from(trackPromptDefaults) : null;
        int maxChars = options.chunk().maxChars();
        this.chunkDetector = new IncrementalBoundaryDetector(maxChars, options.chunk().minChars(), tau,
                decideChars > 0 ? decideChars : maxChars, options.chunk().window());
    }

    public StagedOptions options() {
        return options;
    }

    public StagedPrompts prompts() {
        return prompts;
    }

    public StagedModels models() {
        return models;
    }

    // 트랙 라우터가 꺼져 있으면 null — 청크 러너와 같은 규칙
    public TrackRouting routing() {
        return routing;
    }

    public IncrementalBoundaryDetector chunkDetector() {
        return chunkDetector;
    }

    public int minFragmentChars() {
        return options.chunk().minFragmentChars();
    }
}
