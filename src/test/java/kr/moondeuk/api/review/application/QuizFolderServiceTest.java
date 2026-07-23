package kr.moondeuk.api.review.application;

import kr.moondeuk.api.review.domain.QuizCommand;
import kr.moondeuk.api.review.domain.QuizFolder;
import kr.moondeuk.api.review.domain.SourceType;
import kr.moondeuk.api.review.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.repository.QuizFolderRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuizFolderServiceTest {

    InMemoryQuizFolderRepository folderRepository = new InMemoryQuizFolderRepository();
    QuizFolderService folderService = new QuizFolderService(folderRepository);

    private QuizFolder savedFolder(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "원래 이름",
                List.of(new QuizCommand("DDD란?", "도메인 주도 설계"))).folder();
        return folderRepository.save(folder);
    }

    @Nested
    class 폴더_이름_수정 {

        @Test
        void 이름을_수정하고_수정된_폴더를_반환한다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when
            QuizFolder renamed = folderService.rename("member-1", folder.getId(), "새 이름");

            // then
            assertThat(renamed.getName()).isEqualTo("새 이름");
            assertThat(folderRepository.findById(folder.getId()).orElseThrow().getName())
                    .isEqualTo("새 이름");
        }

        @Test
        void 없는_폴더면_QuizFolderNotFoundException을_던진다() {
            assertThatThrownBy(() -> folderService.rename("member-1", "no-such-folder", "이름"))
                    .isInstanceOf(QuizFolderNotFoundException.class);
        }

        @Test
        void 타인의_폴더면_QuizFolderAccessDeniedException을_던진다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when & then
            assertThatThrownBy(() -> folderService.rename("stranger", folder.getId(), "이름"))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
        }

        @Test
        void 빈_이름이면_IllegalArgumentException을_던진다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when & then
            assertThatThrownBy(() -> folderService.rename("member-1", folder.getId(), " "))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    class 폴더_삭제 {

        @Test
        void 폴더를_삭제하면_조회되지_않는다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when
            folderService.delete("member-1", folder.getId());

            // then
            assertThat(folderRepository.findById(folder.getId())).isEmpty();
        }

        @Test
        void 없는_폴더면_QuizFolderNotFoundException을_던진다() {
            assertThatThrownBy(() -> folderService.delete("member-1", "no-such-folder"))
                    .isInstanceOf(QuizFolderNotFoundException.class);
        }

        @Test
        void 타인의_폴더면_QuizFolderAccessDeniedException을_던지고_삭제하지_않는다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when & then
            assertThatThrownBy(() -> folderService.delete("stranger", folder.getId()))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
            assertThat(folderRepository.findById(folder.getId())).isPresent();
        }
    }

    static class InMemoryQuizFolderRepository implements QuizFolderRepository {

        final Map<String, QuizFolder> store = new HashMap<>();

        @Override
        public QuizFolder save(QuizFolder folder) {
            store.put(folder.getId(), folder);
            return folder;
        }

        @Override
        public Optional<QuizFolder> findById(String folderId) {
            return Optional.ofNullable(store.get(folderId));
        }

        @Override
        public void delete(QuizFolder folder) {
            store.remove(folder.getId());
        }
    }
}
