package kr.moondeuk.api.content.repository;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;

import java.util.List;
import java.util.Optional;

public interface ContentRepository {

    Content save(Content content);

    Optional<Content> findById(String id);

    // LLM 입력 토큰 수 컬럼만 갱신한다 — 행 전체를 덮어쓰는 save 는 그사이 바뀐 내용(URL·크기)을 되돌릴 수 있다
    void updateLlmInputTokens(String id, int llmInputTokens);

    Optional<Content> findByMemberIdAndNotionPageId(String memberId, String notionPageId);

    // 워크벤치 UI 파일 선택용 — 회원의 특정 형식 콘텐츠를 최신순으로
    List<Content> findAllByMemberIdAndFileType(String memberId, FileType fileType);
}
