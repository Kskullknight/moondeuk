package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 운영 생성 경로 모델(생성·PDF 변환·폴더 제목)이 "openai:" 인데 OPENAI_API_KEY 가 비어 있으면 기동을 거부한다 (DEV-590, DEV-596).
 *
 * 키가 없으면 OpenAiLlmClient 는 호출 시점에 설정 예외를 던지는데, 잡 실패 코드로는 UNKNOWN 이고 메시지에 설정 이름이
 * 실린다. 배포 뒤 모든 생성이 그렇게 실패하는 대신 컨테이너가 뜨지 않아 ECS 헬스체크가 롤아웃을 막게 한다.
 * 워크벤치 드롭다운에서 고르는 openai: 모델은 대상이 아니다 — 로컬은 키 없이도 Bedrock 모델로 뜬다.
 */
@Component
public class OpenAiModelKeyCheck {

    public OpenAiModelKeyCheck(OpenAiProperties properties,
                               @Value("${app.review.generation.cluster.generation-model-id}") String generationModelId,
                               @Value("${app.review.generation.pdf.transcribe.model-id}") String transcribeModelId,
                               @Value("${app.review.generation.folder-title.model-id}") String folderTitleModelId,
                               @Value("${app.review.generation.folder-title.enabled}") boolean folderTitleEnabled) {
        if (properties.isConfigured()) {
            return;
        }
        List<String> openAiSettings = new ArrayList<>();
        if (isOpenAi(generationModelId)) {
            openAiSettings.add("CLUSTER_GENERATION_MODEL_ID=" + generationModelId.strip());
        }
        if (isOpenAi(transcribeModelId)) {
            openAiSettings.add("PDF_TRANSCRIBE_MODEL_ID=" + transcribeModelId.strip());
        }
        // 폴더 제목도 라우터 경유(DEV-596). 꺼져 있으면 호출되지 않으므로 검사하지 않는다
        if (folderTitleEnabled && isOpenAi(folderTitleModelId)) {
            openAiSettings.add("FOLDER_TITLE_MODEL_ID=" + folderTitleModelId.strip());
        }
        if (!openAiSettings.isEmpty()) {
            throw new IllegalStateException("운영 생성 모델이 OpenAI(" + String.join(", ", openAiSettings)
                    + ")인데 OPENAI_API_KEY 가 비어 있어 기동을 거부합니다");
        }
    }

    private static boolean isOpenAi(String modelId) {
        return modelId != null && modelId.strip().startsWith(OpenAiLlmClient.MODEL_PREFIX);
    }
}
