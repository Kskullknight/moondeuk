package kr.moondeuk.api.content.repository;

import kr.moondeuk.api.content.domain.FileType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface FileJpaRepository extends JpaRepository<FileJpaEntity, String> {

    Optional<FileJpaEntity> findByMemberIdAndNotionPageId(String memberId, String notionPageId);

    // 하드 삭제 purge 용
    List<FileJpaEntity> findAllByMemberId(String memberId);

    List<FileJpaEntity> findAllByMemberIdAndFileTypeOrderByCreatedAtDesc(String memberId, FileType fileType);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE FileJpaEntity f SET f.llmInputTokens = :llmInputTokens WHERE f.id = :id")
    int updateLlmInputTokens(@Param("id") String id, @Param("llmInputTokens") int llmInputTokens);
}
