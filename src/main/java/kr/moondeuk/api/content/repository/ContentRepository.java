package kr.moondeuk.api.content.repository;

import kr.moondeuk.api.content.domain.Content;

import java.util.Optional;

public interface ContentRepository {

    Content save(Content content);

    Optional<Content> findById(String id);

    Optional<Content> findByMemberIdAndNotionPageId(String memberId, String notionPageId);
}
