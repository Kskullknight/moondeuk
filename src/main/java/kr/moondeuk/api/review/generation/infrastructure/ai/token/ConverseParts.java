package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;

import java.util.List;

// 실제 converse 호출과 토큰 계산(CountTokens)이 같은 요청 조립을 공유하기 위한 프로젝트 소유 모델.
// 호출 측이 이 팩토리로 조립하면 계산 요청과 실호출 요청이 이중 조립으로 어긋나는 것을 막는다.
public record ConverseParts(List<SystemContentBlock> system, List<Message> messages) {

    // system 텍스트 + USER 텍스트 단일 메시지 — summarize 등 평문 호출 경로의 조립.
    public static ConverseParts systemAndUserText(String systemPrompt, String userPrompt) {
        return new ConverseParts(
                List.of(SystemContentBlock.fromText(systemPrompt)),
                List.of(Message.builder()
                        .role(ConversationRole.USER)
                        .content(ContentBlock.fromText(userPrompt))
                        .build()));
    }

    public ConverseTokensRequest toTokensRequest() {
        return ConverseTokensRequest.builder()
                .system(system)
                .messages(messages)
                .build();
    }
}
