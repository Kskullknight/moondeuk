package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ConversePartsTest {

    @Nested
    class 시스템과_사용자_텍스트_조립 {

        @Test
        void system_텍스트와_USER_단일_텍스트_메시지로_조립한다() {
            // given & when
            ConverseParts parts = ConverseParts.systemAndUserText("시스템 지시", "사용자 요청");

            // then
            assertThat(parts.system()).containsExactly(SystemContentBlock.fromText("시스템 지시"));
            assertThat(parts.messages()).containsExactly(Message.builder()
                    .role(ConversationRole.USER)
                    .content(ContentBlock.fromText("사용자 요청"))
                    .build());
        }
    }

    @Nested
    class 토큰_계산_요청_변환 {

        @Test
        void 같은_system과_messages를_그대로_담는다() {
            // given
            List<SystemContentBlock> system = List.of(SystemContentBlock.fromText("s"));
            List<Message> messages = List.of(Message.builder()
                    .role(ConversationRole.USER)
                    .content(ContentBlock.fromText("u"))
                    .build());
            ConverseParts parts = new ConverseParts(system, messages);

            // when
            ConverseTokensRequest request = parts.toTokensRequest();

            // then
            assertThat(request.system()).isEqualTo(system);
            assertThat(request.messages()).isEqualTo(messages);
        }
    }
}
