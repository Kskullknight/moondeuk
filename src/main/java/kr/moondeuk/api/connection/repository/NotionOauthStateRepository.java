package kr.moondeuk.api.connection.repository;

import kr.moondeuk.api.connection.domain.NotionOauthState;

import java.time.Instant;
import java.util.Optional;

public interface NotionOauthStateRepository {

    NotionOauthState save(NotionOauthState state);

    // 조회와 동시에 삭제하는 일회용 소비
    Optional<NotionOauthState> consume(String state);

    void deleteAllExpired(Instant now);
}
