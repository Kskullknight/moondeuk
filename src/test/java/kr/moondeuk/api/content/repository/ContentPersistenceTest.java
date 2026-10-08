package kr.moondeuk.api.content.repository;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContentPersistenceTest extends AbstractPersistenceTest {

    @Autowired
    ContentRepositoryImpl contentRepository;

    @Autowired
    FileJpaRepository fileJpaRepository;

    Content saveNotionContent(String contentId, String memberId, String notionPageId) {
        return contentRepository.save(Content.createFromNotion(
                contentId, memberId, "페이지", FileType.MD, 42L, "https://s3/" + contentId + ".md", notionPageId));
    }

    @Nested
    class 노션_페이지_식별_조회 {

        @Test
        void 멤버ID와_노션페이지ID로_콘텐츠를_조회한다() {
            // given
            Content saved = saveNotionContent("content-1", "member-1", "notion-page-1");

            // when
            Optional<Content> found = contentRepository.findByMemberIdAndNotionPageId("member-1", "notion-page-1");

            // then
            assertThat(found).isPresent();
            assertThat(found.get().getId()).isEqualTo(saved.getId());
            assertThat(found.get().getNotionPageId()).isEqualTo("notion-page-1");
        }

        @Test
        void notionPageId가_없는_파일업로드_콘텐츠는_NULL로_저장되고_여러_건_공존한다() {
            // given
            contentRepository.save(Content.create("content-1", "member-1", "a.pdf", FileType.PDF, 1L, "https://s3/a.pdf"));
            contentRepository.save(Content.create("content-2", "member-1", "b.pdf", FileType.PDF, 1L, "https://s3/b.pdf"));

            // when
            fileJpaRepository.flush();

            // then
            assertThat(contentRepository.findById("content-1")).isPresent();
            assertThat(contentRepository.findById("content-2")).isPresent();
        }

        @Test
        void 같은_멤버가_같은_노션페이지를_중복_저장하면_유니크_제약_위반이_발생한다() {
            // given
            saveNotionContent("content-1", "member-1", "notion-page-1");

            // when & then
            saveNotionContent("content-2", "member-1", "notion-page-1");
            assertThatThrownBy(fileJpaRepository::flush)
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        void 다른_멤버는_같은_노션페이지ID를_저장할_수_있다() {
            // given
            saveNotionContent("content-1", "member-1", "notion-page-1");

            // when
            saveNotionContent("content-2", "member-2", "notion-page-1");
            fileJpaRepository.flush();

            // then
            assertThat(contentRepository.findByMemberIdAndNotionPageId("member-1", "notion-page-1")).isPresent();
            assertThat(contentRepository.findByMemberIdAndNotionPageId("member-2", "notion-page-1")).isPresent();
        }
    }

    @Nested
    class LLM_입력_토큰_수 {

        @Test
        void 토큰_수를_갱신하면_그_값만_저장되고_다른_컬럼은_그대로다() {
            // given
            Content saved = saveNotionContent("content-1", "member-1", "notion-page-1");

            // when
            contentRepository.updateLlmInputTokens("content-1", 13_000);

            // then
            Content found = contentRepository.findById("content-1").orElseThrow();
            assertThat(found.getLlmInputTokens()).isEqualTo(13_000);
            assertThat(found.getFileSize()).isEqualTo(saved.getFileSize());
            assertThat(found.getUrl()).isEqualTo(saved.getUrl());
            assertThat(found.getNotionPageId()).isEqualTo("notion-page-1");
        }

        @Test
        void 내용을_갱신해_저장하면_토큰_수가_NULL로_저장된다() {
            // given
            saveNotionContent("content-1", "member-1", "notion-page-1");
            contentRepository.updateLlmInputTokens("content-1", 13_000);
            Content measured = contentRepository.findById("content-1").orElseThrow();

            // when
            measured.refreshContent(99L, measured.getUrl());
            contentRepository.save(measured);
            fileJpaRepository.flush();

            // then
            assertThat(contentRepository.findById("content-1").orElseThrow().getLlmInputTokens()).isNull();
        }
    }
}
