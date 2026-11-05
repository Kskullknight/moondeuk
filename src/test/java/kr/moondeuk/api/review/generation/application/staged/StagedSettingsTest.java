package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.application.GenerationModels;
import kr.moondeuk.api.review.generation.domain.sentence.StreamingChunkingState.Params;
import kr.moondeuk.api.support.StagedPromptsSupport;
import kr.moondeuk.api.support.TrackPromptsSupport;

// 단계 경로 설정(DEV-694) — 큐 워커들이 운영 STAGED 와 같은 옵션·프롬프트·모델·트랙 라우팅을 쓰고,
// 문장 청킹은 증분 streaming 판정기(STAGED 청크 상한·하한 + tau·판정 글자 수 프로퍼티)로 한다.
class StagedSettingsTest {

    private static StagedSettings settings(boolean routerEnabled, double tau, int decideChars) {
        return new StagedSettings(StagedPromptsSupport.realDefaults(), TrackPromptsSupport.realDefaults(),
                new GenerationModels("gen-model", "title-model"), "transcribe-model", routerEnabled, tau, decideChars);
    }

    @Nested
    class 운영_STAGED_와_같은_값 {

        @Test
        void 옵션은_실험_기본값이고_전사는_전사_모델_나머지는_생성_모델이다() {
            // when
            StagedSettings settings = settings(false, 0, 5000);

            // then
            assertThat(settings.options()).isEqualTo(StagedOptions.defaults());
            assertThat(settings.models().transcribe()).isEqualTo("transcribe-model");
            assertThat(settings.models().concept()).isEqualTo("gen-model");
            assertThat(settings.models().generate()).isEqualTo("gen-model");
            assertThat(settings.models().filter()).isEqualTo("gen-model");
            assertThat(settings.prompts()).isEqualTo(StagedPromptsSupport.realDefaults().defaults());
        }

        @Test
        void 트랙_라우터는_켰을_때만_있다() {
            assertThat(settings(false, 0, 5000).routing()).isNull();
            assertThat(settings(true, 0, 5000).routing()).isNotNull();
        }
    }

    @Nested
    class 증분_청킹 {

        @Test
        void 판정기는_STAGED_청크_상한_하한과_창_크기에_tau_와_판정_글자_수를_더한다() {
            // when
            StagedSettings settings = settings(false, 0.55, 6000);

            // then
            assertThat(settings.chunkDetector().params()).isEqualTo(new Params(
                    StagedOptions.DEFAULT_MAX_CHARS, StagedOptions.DEFAULT_MIN_CHARS, 0.55, 6000,
                    StagedOptions.defaults().chunk().window()));
            assertThat(settings.minFragmentChars()).isEqualTo(StagedOptions.defaults().chunk().minFragmentChars());
        }

        @Test
        void 판정_글자_수를_비우면_청크_상한과_같다() {
            // when
            StagedSettings settings = settings(false, 0, 0);

            // then
            assertThat(settings.chunkDetector().params().decideChars()).isEqualTo(StagedOptions.DEFAULT_MAX_CHARS);
        }
    }
}
