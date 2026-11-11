package kr.moondeuk.api.review.quiz.application;

import kr.moondeuk.api.review.quiz.application.dto.FolderQueueQuiz;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.Collection;
import kr.moondeuk.api.review.quiz.application.dto.FolderCycleProgress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 폴더 큐(DEV-648): 폴더 한 곳의 퀴즈 전부를 잠금화면 기본 큐로 준다.
// review_card·review_log 는 보지 않고 폴더 애그리거트만 읽는다.
class FolderQueueServiceTest {

    final InMemoryFolderRepository folders = new InMemoryFolderRepository();
    final FakeCycleProgressReader progress = new FakeCycleProgressReader();
    final FolderQueueService service = new FolderQueueService(folders, progress);

    @Nested
    class 내_폴더 {

        @Test
        void 활성_폴더의_퀴즈를_퀴즈_id_오름차순으로_준다() {
            // given
            QuizFolder folder = folders.save(folderOf("member-1", "q0", "q1", "q2"));
            List<String> expected = folder.getQuizzes().stream()
                    .map(Quiz::getId).sorted().toList();

            // when
            List<FolderQueueQuiz> queue = service.queue("member-1", folder.getId());

            // then
            assertThat(queue).extracting(FolderQueueQuiz::quizId).containsExactlyElementsOf(expected);
        }

        @Test
        void 질문_정답_보기_저장_순서_출처_예시_여부를_싣는다() {
            // given — 출처 태깅된 퀴즈 1건
            QuizCommand command = new QuizCommand("질문", "정답", List.of("정답", "오답1", "오답2", "오답3"))
                    .withSource("file-1", "공부 노트", SourceType.NOTION);
            QuizFolder folder = folders.save(QuizFolder.create("member-1", SourceType.NOTION, "file-1", "폴더",
                    List.of(command)).folder());
            Quiz saved = folder.getQuizzes().get(0);

            // when
            List<FolderQueueQuiz> queue = service.queue("member-1", folder.getId());

            // then — 보기는 저장 순서 그대로(생성 시 셔플됨, DEV-420), 정답은 보기 번호의 텍스트
            assertThat(queue).singleElement().satisfies(quiz -> {
                assertThat(quiz.quizId()).isEqualTo(saved.getId());
                assertThat(quiz.question()).isEqualTo("질문");
                assertThat(quiz.answer()).isEqualTo("정답");
                assertThat(quiz.choices()).containsExactlyElementsOf(saved.getChoices());
                assertThat(quiz.sourceName()).isEqualTo("공부 노트");
                assertThat(quiz.sourceType()).isEqualTo(SourceType.NOTION);
                assertThat(quiz.sourceFileId()).isEqualTo("file-1");   // 회독 순환 큐 파일 그룹핑 키 (DEV-649)
                assertThat(quiz.example()).isFalse();
            });
        }

        @Test
        void 이번_회독에_푼_퀴즈만_solvedInCycle_true() {
            // given — 리더가 "이번 회독에 푼 퀴즈 id" 를 준다(판정 규칙은 리포트 모듈 몫)
            QuizFolder folder = folders.save(folderOf("member-1", "q0", "q1", "q2"));
            String solvedId = folder.getQuizzes().get(1).getId();
            progress.solved.put(folder.getId(), Set.of(solvedId));

            // when
            List<FolderQueueQuiz> queue = service.queue("member-1", folder.getId());

            // then
            assertThat(queue).filteredOn(FolderQueueQuiz::solvedInCycle)
                    .extracting(FolderQueueQuiz::quizId).containsExactly(solvedId);
        }

        @Test
        void 풀이_기록이_없으면_전부_false() {
            // given
            QuizFolder folder = folders.save(folderOf("member-1", "q0", "q1"));

            // when
            List<FolderQueueQuiz> queue = service.queue("member-1", folder.getId());

            // then
            assertThat(queue).extracting(FolderQueueQuiz::solvedInCycle).containsOnly(false);
        }

        @Test
        void 비활성_폴더면_빈_목록() {
            // given
            QuizFolder folder = folderOf("member-1", "q0");
            folder.deactivate();
            folders.save(folder);

            // when
            List<FolderQueueQuiz> queue = service.queue("member-1", folder.getId());

            // then
            assertThat(queue).isEmpty();
        }

        @Test
        void 퀴즈가_없으면_빈_목록() {
            // given — 퀴즈를 모두 지운 폴더
            QuizFolder folder = folderOf("member-1", "q0");
            folder.removeQuiz(folder.getQuizzes().get(0).getId());
            folders.save(folder);

            // when
            List<FolderQueueQuiz> queue = service.queue("member-1", folder.getId());

            // then
            assertThat(queue).isEmpty();
        }
    }

    @Nested
    class 접근_불가 {

        @Test
        void 없는_폴더면_404_예외() {
            // when & then — 소프트 삭제 폴더도 저장소가 비워서 돌려주므로 같은 경로다
            assertThatThrownBy(() -> service.queue("member-1", "ghost-folder"))
                    .isInstanceOf(QuizFolderNotFoundException.class);
        }

        @Test
        void 남의_폴더면_403_예외() {
            // given
            QuizFolder others = folders.save(folderOf("member-2", "q0"));

            // when & then
            assertThatThrownBy(() -> service.queue("member-1", others.getId()))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
        }
    }

    private static QuizFolder folderOf(String memberId, String... questions) {
        List<QuizCommand> commands = Arrays.stream(questions)
                .map(q -> new QuizCommand(q, "a-" + q, List.of("a-" + q, "b-" + q, "c-" + q, "d-" + q)))
                .toList();
        return QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더", commands).folder();
    }

    static class FakeCycleProgressReader implements FolderCycleProgressReader {

        final Map<String, Set<String>> solved = new HashMap<>();

        @Override
        public Map<String, FolderCycleProgress> progressOf(Collection<String> folderIds) {
            return Map.of();
        }

        @Override
        public Set<String> solvedQuizIdsInCycle(String folderId) {
            return solved.getOrDefault(folderId, Set.of());
        }
    }

    // 실제 저장소처럼 소프트 삭제 폴더는 findById 에서 빠진다(여기선 저장하지 않는 것으로 표현).
    static class InMemoryFolderRepository implements QuizFolderRepository {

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
        public List<QuizFolder> findAllByMemberId(String memberId) {
            return store.values().stream()
                    .filter(folder -> folder.isOwnedBy(memberId))
                    .sorted(Comparator.comparing(QuizFolder::getUpdatedAt).reversed())
                    .toList();
        }

        @Override
        public void delete(QuizFolder folder) {
            store.remove(folder.getId());
        }
    }
}
