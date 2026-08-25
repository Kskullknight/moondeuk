package kr.moondeuk.api.content.repository;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;

import java.util.List;
import java.util.Optional;

public interface ContentRepository {

    Content save(Content content);

    Optional<Content> findById(String id);

    Optional<Content> findByMemberIdAndNotionPageId(String memberId, String notionPageId);

    // 워크벤치 UI 파일 선택용 — 회원의 특정 형식 콘텐츠를 최신순으로
    List<Content> findAllByMemberIdAndFileType(String memberId, FileType fileType);
}
