package kr.moondeuk.api.review.quiz.application;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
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
    FakeFolderProgressReader progressReader = new FakeFolderProgressReader();
    QuizFolderService folderService = new QuizFolderService(folderRepository, progressReader,
            folderIds -> Map.of());

    private QuizFolder savedFolder(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "원래 이름",
                List.of(new QuizCommand("DDD란?", "도메인 주도 설계"))).folder();
        return folderRepository.save(folder);
    }

    // 생성 중 폴더(DEV-694) — 큐 경로가 문항을 붙이는 동안 애그리거트를 다시 저장하면 새 문항이 지워진다. 끝날 때까지 편집을 막는다
    @Nested
    class 생성_중_폴더 {

        private QuizFolder generatingFolder() {
            return folderRepository.save(QuizFolder.createEmpty("member-1", "생성 중", List.of(), "job-1"));
        }

        @Test
        void 이름을_바꿀_수_없다() {
            // given
            QuizFolder folder = generatingFolder();

            // when & then
            assertThatThrownBy(() -> folderService.update("member-1", folder.getId(), "새 이름", null))
                    .isInstanceOf(kr.moondeuk.api.review.quiz.exception.QuizFolderGeneratingException.class);
            assertThat(folderRepository.findById(folder.getId()).orElseThrow().getName()).isEqualTo("생성 중");
        }

        @Test
        void 활성을_바꿀_수_없다() {
            // given
            QuizFolder folder = generatingFolder();

            // when & then
            assertThatThrownBy(() -> folderService.update("member-1", folder.getId(), null, false))
                    .isInstanceOf(kr.moondeuk.api.review.quiz.exception.QuizFolderGeneratingException.class);
        }

        @Test
        void 삭제할_수_없다() {
            // given
            QuizFolder folder = generatingFolder();

            // when & then
            assertThatThrownBy(() -> folderService.delete("member-1", folder.getId()))
                    .isInstanceOf(kr.moondeuk.api.review.quiz.exception.QuizFolderGeneratingException.class);
            assertThat(folderRepository.findById(folder.getId())).isPresent();
        }
    }

    @Nested
    class 폴더_목록_조회 {

        @Test
        void 내_폴더만_반환한다() {
            // given
            QuizFolder mine = savedFolder("member-1");
            savedFolder("member-2");

            // when
            var folders = folderService.list("member-1");

            // then
            assertThat(folders).hasSize(1);
            assertThat(folders.get(0).folder().getId()).isEqualTo(mine.getId());
        }

        @Test
        void 폴더별_진척도_분자를_함께_반환한다() {
            // given
            QuizFolder folder = savedFolder("member-1");
            progressReader.rows.add(new kr.moondeuk.api.review.quiz.repository.FolderProgressRow(folder.getId(), 0.5));

            // when
            var folders = folderService.list("member-1");

            // then
            assertThat(folders.get(0).progressSum()).isEqualTo(0.5);
        }

        @Test
        void 채점_이력이_없는_폴더는_진척도_분자가_0이다() {
            // given
            savedFolder("member-1");

            // when
            var folders = folderService.list("member-1");

            // then
            assertThat(folders.get(0).progressSum()).isZero();
        }

        @Test
        void 폴더가_없으면_빈_목록을_반환한다() {
            assertThat(folderService.list("member-1")).isEmpty();
        }
    }

    @Nested
    class 폴더_이름_수정 {

        @Test
        void 이름을_수정하고_수정된_폴더를_반환한다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when
            QuizFolder renamed = folderService.update("member-1", folder.getId(), "새 이름", null);

            // then
            assertThat(renamed.getName()).isEqualTo("새 이름");
            assertThat(folderRepository.findById(folder.getId()).orElseThrow().getName())
                    .isEqualTo("새 이름");
        }

        @Test
        void 없는_폴더면_QuizFolderNotFoundException을_던진다() {
            assertThatThrownBy(() -> folderService.update("member-1", "no-such-folder", "이름", null))
                    .isInstanceOf(QuizFolderNotFoundException.class);
        }

        @Test
        void 타인의_폴더면_QuizFolderAccessDeniedException을_던진다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when & then
            assertThatThrownBy(() -> folderService.update("stranger", folder.getId(), "이름", null))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
        }

        @Test
        void 빈_이름이면_IllegalArgumentException을_던진다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when & then
            assertThatThrownBy(() -> folderService.update("member-1", folder.getId(), " ", null))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 수정할_필드가_없으면_IllegalArgumentException을_던진다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when & then
            assertThatThrownBy(() -> folderService.update("member-1", folder.getId(), null, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    class 폴더_활성_비활성 {

        @Test
        void 비활성화하면_폴더와_하위_퀴즈_전체가_비활성화된다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when
            QuizFolder updated = folderService.update("member-1", folder.getId(), null, false);

            // then
            assertThat(updated.isActive()).isFalse();
            assertThat(updated.getQuizzes()).allSatisfy(quiz -> assertThat(quiz.isActive()).isFalse());
        }

        @Test
        void 다시_활성화하면_하위_퀴즈도_전부_활성화된다() {
            // given
            QuizFolder folder = savedFolder("member-1");
            folderService.update("member-1", folder.getId(), null, false);

            // when
            QuizFolder updated = folderService.update("member-1", folder.getId(), null, true);

            // then
            assertThat(updated.isActive()).isTrue();
            assertThat(updated.getQuizzes()).allSatisfy(quiz -> assertThat(quiz.isActive()).isTrue());
        }

        @Test
        void 이름과_활성_상태를_한_번에_수정할_수_있다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when
            QuizFolder updated = folderService.update("member-1", folder.getId(), "새 이름", false);

            // then
            assertThat(updated.getName()).isEqualTo("새 이름");
            assertThat(updated.isActive()).isFalse();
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

    @Nested
    class 폴더_단건_조회 {

        @Test
        void 목록_항목과_동일한_요약을_반환한다() {
            // given
            QuizFolder folder = savedFolder("member-1");
            progressReader.rows.add(new kr.moondeuk.api.review.quiz.repository.FolderProgressRow(folder.getId(), 1.0));

            // when
            var summary = folderService.summary("member-1", folder.getId());

            // then — 목록 조회와 같은 값(DEV-401 완료 조건)
            var listed = folderService.list("member-1").get(0);
            assertThat(summary.folder().getId()).isEqualTo(listed.folder().getId());
            assertThat(summary.progressSum()).isEqualTo(listed.progressSum());
        }

        @Test
        void 남의_폴더면_접근_거부다() {
            QuizFolder folder = savedFolder("member-1");
            assertThatThrownBy(() -> folderService.summary("member-2", folder.getId()))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
        }

        @Test
        void 없는_폴더면_찾을_수_없음이다() {
            assertThatThrownBy(() -> folderService.summary("member-1", "nope"))
                    .isInstanceOf(QuizFolderNotFoundException.class);
        }
    }

    static class FakeFolderProgressReader implements kr.moondeuk.api.review.quiz.repository.FolderProgressReader {

        final List<kr.moondeuk.api.review.quiz.repository.FolderProgressRow> rows = new java.util.ArrayList<>();

        @Override
        public List<kr.moondeuk.api.review.quiz.repository.FolderProgressRow> progressSumsByMember(String memberId) {
            return rows;
        }

        @Override
        public double progressSum(String folderId) {
            return rows.stream()
                    .filter(row -> row.folderId().equals(folderId))
                    .mapToDouble(kr.moondeuk.api.review.quiz.repository.FolderProgressRow::progressSum)
                    .sum();
        }
    }

    static class InMemoryQuizFolderRepository implements QuizFolderRepository {

        // DEV-634 재생성 상태 — 이 페이크는 쓰지 않는다.
        @Override
        public RegenerationState regenerationState(String folderId) {
            return new RegenerationState(null, null);
        }

        @Override
        public boolean claimRegeneration(String folderId, String jobId, java.time.Instant reportCompletedAt) {
            return true;
        }

        @Override
        public void releaseRegeneration(String folderId, String jobId) {
        }

        @Override
        public void markRegenerated(String folderId, java.time.Instant now) {
        }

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

        @Override
        public List<QuizFolder> findAllByMemberId(String memberId) {
            return store.values().stream()
                    .filter(folder -> folder.isOwnedBy(memberId))
                    .sorted(java.util.Comparator.comparing(QuizFolder::getUpdatedAt).reversed())
                    .toList();
        }
    }
}
