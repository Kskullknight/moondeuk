package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionOauthStateCodec;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionProperties;
import kr.moondeuk.api.connection.infrastructure.notion.NotionWorkspaceInfo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

@Service
@RequiredArgsConstructor
public class NotionOauthService {

    private final NotionOauthStateCodec stateCodec;
    private final NotionConnectionRepository connectionRepository;
    private final NotionApiClient notionApiClient;
    private final NotionProperties properties;

    public String buildAuthorizeUrl(String memberId) {
        return UriComponentsBuilder.fromUriString(properties.baseUrl() + "/v1/oauth/authorize")
                .queryParam("client_id", properties.clientId())
                .queryParam("response_type", "code")
                .queryParam("owner", "user")
                .queryParam("redirect_uri", properties.redirectUri())
                .queryParam("state", stateCodec.issue(memberId, properties.stateTtl()))
                .encode()
                .toUriString();
    }

    // state 검증 → code 교환 → 커넥션 upsert. 커밋 후 페이지 수집은 호출자(컨트롤러)가 트리거한다.
    @Transactional
    public String handleCallback(String code, String state) {
        String memberId = stateCodec.verify(state);

        NotionWorkspaceInfo info = notionApiClient.exchangeCode(code);

        NotionConnection connection = connectionRepository
                .findByMemberIdAndWorkspaceId(memberId, info.workspaceId())
                .map(existing -> {
                    existing.reconnect(info.accessToken(), info.workspaceName(), info.botId());
                    return existing;
                })
                .orElseGet(() -> NotionConnection.connect(
                        memberId, info.workspaceId(),
                        info.workspaceName(), info.botId(), info.accessToken()));

        return connectionRepository.save(connection).getId();
    }
}
