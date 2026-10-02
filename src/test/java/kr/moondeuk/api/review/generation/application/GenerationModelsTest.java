package kr.moondeuk.api.review.generation.application;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 운영 역할별 모델 — 비어 있으면 기동을 거부한다. 예전엔 비면 null 이 되어 Bedrock 클라이언트 기본 모델로 조용히 떨어졌다 (DEV-596)
class GenerationModelsTest {

    @Test
    void 역할별_모델을_앞뒤_공백_없이_돌려준다() {
        GenerationModels models = new GenerationModels(" openai:gpt-6-luna ", "us.anthropic.claude-haiku-4-5-20251001-v1:0");

        assertThat(models.generation()).isEqualTo("openai:gpt-6-luna");
        assertThat(models.folderTitle()).isEqualTo("us.anthropic.claude-haiku-4-5-20251001-v1:0");
    }

    @Test
    void 생성_모델이_비면_기동을_거부한다() {
        assertThatThrownBy(() -> new GenerationModels(" ", "title-model"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CLUSTER_GENERATION_MODEL_ID");
    }

    @Test
    void 폴더_제목_모델이_비면_기동을_거부한다() {
        assertThatThrownBy(() -> new GenerationModels("gen-model", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FOLDER_TITLE_MODEL_ID");
    }
}
