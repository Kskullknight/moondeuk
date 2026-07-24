package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionOauthState;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.repository.NotionOauthStateRepository;
import kr.moondeuk.api.connection.exception.InvalidOauthStateException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionProperties;
import kr.moondeuk.api.connection.infrastructure.notion.NotionWorkspaceInfo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Instant;

@Service
@RequiredArgsConstructor
public class NotionOauthService {

    private final NotionOauthStateRepository stateRepository;
    private final NotionConnectionRepository connectionRepository;
    private final NotionApiClient notionApiClient;
    private final NotionProperties properties;

    @Transactional
    public String buildAuthorizeUrl(String memberId) {
        stateRepository.deleteAllExpired(Instant.now());
        NotionOauthState state = stateRepository.save(
                NotionOauthState.issue(memberId, properties.stateTtl()));
        return UriComponentsBuilder.fromUriString(properties.baseUrl() + "/v1/oauth/authorize")
                .queryParam("client_id", properties.clientId())
                .queryParam("response_type", "code")
                .queryParam("owner", "user")
                .queryParam("redirect_uri", properties.redirectUri())
                .queryParam("state", state.getState())
                .encode()
                .toUriString();
    }

    // state consume → code 교환 → 커넥션 upsert. 커밋 후 페이지 수집은 호출자(컨트롤러)가 트리거한다.
    @Transactional
    public String handleCallback(String code, String state) {
        NotionOauthState consumed = stateRepository.consume(state)
                .orElseThrow(InvalidOauthStateException::new);
        if (consumed.isExpired()) {
            throw new InvalidOauthStateException();
        }

        NotionWorkspaceInfo info = notionApiClient.exchangeCode(code);

        NotionConnection connection = connectionRepository
                .findByMemberIdAndWorkspaceId(consumed.getMemberId(), info.workspaceId())
                .map(existing -> {
                    existing.reconnect(info.accessToken(), info.workspaceName(), info.botId());
                    return existing;
                })
                .orElseGet(() -> NotionConnection.connect(
                        consumed.getMemberId(), info.workspaceId(),
                        info.workspaceName(), info.botId(), info.accessToken()));

        return connectionRepository.save(connection).getId();
    }
}
