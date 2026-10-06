package kr.moondeuk.api.review.generation.application;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 운영 생성 경로의 역할별 모델 (DEV-596) — 호출부가 모델을 늘 넘기도록 한 곳에서 해석한다.
 *
 * generation: 통째 생성(WHOLE_FILE)·PDF 슬라이스·클러스터 생성·개념 추출·짧은 문서 폴백·적층 미리보기 공통.
 * folderTitle: 폴더 제목 생성. PDF 텍스트 변환 모델은 PdfTranscriptionService 가 PDF_TRANSCRIBE_MODEL_ID 로 따로 정한다.
 * "openai:" 접두사면 RoutingLlmClient 가 OpenAI 로 보낸다. 비어 있으면 기동을 거부한다 — 예전엔 null 이 되어
 * Bedrock 클라이언트 기본 모델로 조용히 떨어졌다.
 */
@Component
public class GenerationModels {

    private final String generation;
    private final String folderTitle;

    public GenerationModels(@Value("${app.review.generation.cluster.generation-model-id}") String generation,
                            @Value("${app.review.generation.folder-title.model-id}") String folderTitle) {
        this.generation = require(generation, "app.review.generation.cluster.generation-model-id(CLUSTER_GENERATION_MODEL_ID)");
        this.folderTitle = require(folderTitle, "app.review.generation.folder-title.model-id(FOLDER_TITLE_MODEL_ID)");
    }

    private static String require(String modelId, String property) {
        if (modelId == null || modelId.isBlank()) {
            throw new IllegalStateException(property + " 가 비어 있어 기동을 거부합니다");
        }
        return modelId.strip();
    }

    public String generation() {
        return generation;
    }

    public String folderTitle() {
        return folderTitle;
    }
}
