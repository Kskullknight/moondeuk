package kr.moondeuk.api.content.repository;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
public class ContentRepositoryImpl implements ContentRepository {

    private final FileJpaRepository jpa;

    public ContentRepositoryImpl(FileJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public Content save(Content content) {
        jpa.save(toEntity(content));
        return content;
    }

    @Override
    public Optional<Content> findById(String id) {
        return jpa.findById(id).map(ContentRepositoryImpl::toDomain);
    }

    // 호출자(퀴즈 생성 요청 경로)에 트랜잭션이 없어 여기서 열고 커밋한다 — 뒤이어 상한 초과로 요청이 거부돼도 값은 남는다
    @Override
    @Transactional
    public void updateLlmInputTokens(String id, int llmInputTokens) {
        jpa.updateLlmInputTokens(id, llmInputTokens);
    }

    @Override
    public Optional<Content> findByMemberIdAndNotionPageId(String memberId, String notionPageId) {
        return jpa.findByMemberIdAndNotionPageId(memberId, notionPageId).map(ContentRepositoryImpl::toDomain);
    }

    @Override
    public List<Content> findAllByMemberIdAndFileType(String memberId, FileType fileType) {
        return jpa.findAllByMemberIdAndFileTypeOrderByCreatedAtDesc(memberId, fileType).stream()
                .map(ContentRepositoryImpl::toDomain)
                .toList();
    }

    private static FileJpaEntity toEntity(Content content) {
        return new FileJpaEntity(content.getId(), content.getMemberId(), content.getName(),
                content.getFileType(), content.getFileSize(), content.getUrl(), content.getCreatedAt(),
                content.getNotionPageId(), content.getLlmInputTokens());
    }

    private static Content toDomain(FileJpaEntity entity) {
        return Content.reconstitute(entity.id, entity.memberId, entity.name, entity.fileType,
                entity.fileSize, entity.url, entity.createdAt, entity.notionPageId, entity.llmInputTokens);
    }
}
