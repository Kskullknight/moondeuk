package kr.moondeuk.api.review.quiz.application;

import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;

import kr.moondeuk.api.review.quiz.application.dto.FolderQuizzes;
import kr.moondeuk.api.review.quiz.application.dto.QuizDetail;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizChoicesException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizQuestionException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.quiz.exception.QuizNotFoundException;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuizServiceTest {

    InMemoryQuizFolderRepository folderRepository = new InMemoryQuizFolderRepository();
    InMemoryReviewCardRepository cardRepository = new InMemoryReviewCardRepository();
    QuizService quizService = new QuizService(folderRepository, new ReviewCardService(cardRepository));

    private QuizFolder savedFolder(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.NOTION, "source-1", "노트",
                List.of(new QuizCommand("DDD란?", "도메인 주도 설계", java.util.List.of("도메인 주도 설계", "도메인 주도 설계-b2", "도메인 주도 설계-b3", "도메인 주도 설계-b4")),
                        new QuizCommand("TDD란?", "테스트 주도 개발", java.util.List.of("테스트 주도 개발", "테스트 주도 개발-b2", "테스트 주도 개발-b3", "테스트 주도 개발-b4")))).folder();
        return folderRepository.save(folder);
    }

    private static QuizDetail detailOf(FolderQuizzes folderQuizzes, String quizId) {
        return folderQuizzes.quizzes().stream()
                .filter(detail -> detail.quiz().getId().equals(quizId))
                .findFirst()
                .orElseThrow();
    }

    // 생성 중 폴더(DEV-694) — 문항 편집이 애그리거트를 다시 저장하면 워커가 붙인 새 문항이 지워진다. 끝날 때까지 막는다
    @Nested
    class 생성_중_폴더 {

        private QuizFolder generatingFolder() {
            return folderRepository.save(QuizFolder.createEmpty("member-1", "생성 중", List.of(), "job-1"));
        }

        @Test
        void 문항을_추가할_수_없다() {
            // given
            QuizFolder folder = generatingFolder();

            // when & then
            assertThatThrownBy(() -> quizService.addQuiz("member-1", folder.getId(), "질문", "정답"))
                    .isInstanceOf(kr.moondeuk.api.review.quiz.exception.QuizFolderGeneratingException.class);
        }

        @Test
        void 문항을_고치거나_지울_수_없다() {
            // given
            QuizFolder folder = generatingFolder();

            // when & then
            assertThatThrownBy(() -> quizService.editQuiz("member-1", folder.getId(), "quiz-1", "질문", null))
                    .isInstanceOf(kr.moondeuk.api.review.quiz.exception.QuizFolderGeneratingException.class);
            assertThatThrownBy(() -> quizService.deleteQuiz("member-1", folder.getId(), "quiz-1"))
                    .isInstanceOf(kr.moondeuk.api.review.quiz.exception.QuizFolderGeneratingException.class);
        }
    }

    @Nested
    class 퀴즈_목록_조회 {

        @Test
        void 소유한_폴더의_퀴즈_목록을_반환한다() {
            // given
            QuizFolder folder = savedFolder("owner-1");

            // when
            FolderQuizzes found = quizService.getQuizzes("owner-1", folder.getId());

            // then
            assertThat(found.folder().getId()).isEqualTo(folder.getId());
            assertThat(found.quizzes()).hasSize(2);
        }

        @Test
        void 복습_카드가_있으면_복습_메타를_함께_반환한다() {
            // given — 첫 퀴즈만 채점된 카드를 가진 상태
            QuizFolder folder = savedFolder("owner-1");
            String reviewedId = folder.getQuizzes().get(0).getId();
            Instant lastReviewedAt = Instant.parse("2026-07-25T09:00:00Z");
            Instant dueAt = Instant.parse("2026-07-29T09:00:00Z");
            cardRepository.save(ReviewCard.reconstitute(reviewedId, 3.0, 5.0,
                    ReviewCardState.REVIEW, dueAt, lastReviewedAt));

            // when
            FolderQuizzes found = quizService.getQuizzes("owner-1", folder.getId());

            // then
            QuizDetail reviewed = detailOf(found, reviewedId);
            assertThat(reviewed.lastReviewedAt()).isEqualTo(lastReviewedAt);
            assertThat(reviewed.dueAt()).isEqualTo(dueAt);
        }

        @Test
        void 복습_카드가_없는_퀴즈는_복습_메타가_null이다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();

            // when
            QuizDetail detail = detailOf(quizService.getQuizzes("owner-1", folder.getId()), quizId);

            // then
            assertThat(detail.lastReviewedAt()).isNull();
            assertThat(detail.dueAt()).isNull();
        }

        @Test
        void 없는_폴더면_QuizFolderNotFoundException을_던진다() {
            assertThatThrownBy(() -> quizService.getQuizzes("owner-1", "no-such-folder"))
                    .isInstanceOf(QuizFolderNotFoundException.class);
        }

        @Test
        void 타인의_폴더면_QuizFolderAccessDeniedException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");

            // when & then
            assertThatThrownBy(() -> quizService.getQuizzes("stranger", folder.getId()))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
        }
    }

    @Nested
    class 퀴즈_단건_조회 {

        @Test
        void 복습_메타와_함께_퀴즈를_반환한다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();
            Instant dueAt = Instant.parse("2026-07-29T09:00:00Z");
            cardRepository.save(ReviewCard.reconstitute(quizId, null, null,
                    ReviewCardState.LEARNING, dueAt, null));

            // when
            QuizDetail detail = quizService.getQuiz("owner-1", folder.getId(), quizId);

            // then
            assertThat(detail.quiz().getId()).isEqualTo(quizId);
            assertThat(detail.dueAt()).isEqualTo(dueAt);
            assertThat(detail.lastReviewedAt()).isNull();
        }

        @Test
        void 복습_카드가_없으면_복습_메타가_null이다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();

            // when
            QuizDetail detail = quizService.getQuiz("owner-1", folder.getId(), quizId);

            // then
            assertThat(detail.dueAt()).isNull();
            assertThat(detail.lastReviewedAt()).isNull();
        }

        @Test
        void 없는_퀴즈면_QuizNotFoundException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");

            // when & then
            assertThatThrownBy(() -> quizService.getQuiz("owner-1", folder.getId(), "no-such-quiz"))
                    .isInstanceOf(QuizNotFoundException.class);
        }

        @Test
        void 없는_폴더면_QuizFolderNotFoundException을_던진다() {
            assertThatThrownBy(() -> quizService.getQuiz("owner-1", "no-such-folder", "any"))
                    .isInstanceOf(QuizFolderNotFoundException.class);
        }

        @Test
        void 타인의_폴더면_QuizFolderAccessDeniedException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            assertThatThrownBy(() -> quizService.getQuiz("stranger", folder.getId(), quizId))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
        }
    }

    @Nested
    class 퀴즈_수동_추가 {

        @Test
        void 보기_없는_수동_추가는_EmptyQuizChoicesException을_던지고_카드를_만들지_않는다() {
            // given - 수동 추가 API는 아직 객관식 보기를 받지 않는다(outdated). 정책상 보기 없음은 오류.
            QuizFolder folder = savedFolder("member-1");

            // when & then
            assertThatThrownBy(() -> quizService.addQuiz("member-1", folder.getId(), "OOP란?", "객체 지향 프로그래밍"))
                    .isInstanceOf(EmptyQuizChoicesException.class);
            assertThat(cardRepository.store).isEmpty();
        }

        @Test
        void 빈_질문이면_EmptyQuizQuestionException을_던지고_카드를_만들지_않는다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when & then
            assertThatThrownBy(() -> quizService.addQuiz("member-1", folder.getId(), "  ", "정답"))
                    .isInstanceOf(EmptyQuizQuestionException.class);
            assertThat(cardRepository.store).isEmpty();
        }

        @Test
        void 타인의_폴더면_QuizFolderAccessDeniedException을_던진다() {
            // given
            QuizFolder folder = savedFolder("member-1");

            // when & then
            assertThatThrownBy(() -> quizService.addQuiz("stranger", folder.getId(), "질문", "정답"))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
        }
    }

    @Nested
    class 퀴즈_수정 {

        @Test
        void 질문만_보내면_질문만_수정된다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            var target = folder.getQuizzes().get(0);

            // when
            var edited = quizService.editQuiz("owner-1", folder.getId(), target.getId(), "OOP란?", null);

            // then
            assertThat(edited.quiz().getQuestion()).isEqualTo("OOP란?");
            assertThat(edited.quiz().getAnswer()).isEqualTo("도메인 주도 설계");
        }

        @Test
        void 수정_응답에도_복습_메타가_담긴다() {
            // given — 이미 채점된 퀴즈를 수정해도 복습 이력은 그대로 실려야 한다
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();
            Instant lastReviewedAt = Instant.parse("2026-07-25T09:00:00Z");
            Instant dueAt = Instant.parse("2026-07-29T09:00:00Z");
            cardRepository.save(ReviewCard.reconstitute(quizId, 3.0, 5.0,
                    ReviewCardState.REVIEW, dueAt, lastReviewedAt));

            // when
            var edited = quizService.editQuiz("owner-1", folder.getId(), quizId, "OOP란?", null);

            // then
            assertThat(edited.lastReviewedAt()).isEqualTo(lastReviewedAt);
            assertThat(edited.dueAt()).isEqualTo(dueAt);
        }

        @Test
        void 질문과_정답을_함께_수정한다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            var target = folder.getQuizzes().get(0);
            String newAnswer = target.getChoices().get(1); // 정답은 기존 보기 중 하나여야 한다

            // when
            var edited = quizService.editQuiz("owner-1", folder.getId(), target.getId(),
                    "OOP란?", newAnswer);

            // then
            assertThat(edited.quiz().getQuestion()).isEqualTo("OOP란?");
            assertThat(edited.quiz().getAnswer()).isEqualTo(newAnswer);
        }

        @Test
        void 둘_다_없으면_IllegalArgumentException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            assertThatThrownBy(() -> quizService.editQuiz("owner-1", folder.getId(), quizId, null, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 없는_퀴즈면_QuizNotFoundException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");

            // when & then
            assertThatThrownBy(() -> quizService.editQuiz("owner-1", folder.getId(),
                    "no-such-quiz", "질문", null))
                    .isInstanceOf(kr.moondeuk.api.review.quiz.exception.QuizNotFoundException.class);
        }

        @Test
        void 타인의_폴더면_QuizFolderAccessDeniedException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            assertThatThrownBy(() -> quizService.editQuiz("stranger", folder.getId(), quizId, "질문", null))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
        }
    }

    @Nested
    class 퀴즈_삭제 {

        @Test
        void 퀴즈를_삭제하면_폴더에서_제거된다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();

            // when
            quizService.deleteQuiz("owner-1", folder.getId(), quizId);

            // then
            QuizFolder found = folderRepository.findById(folder.getId()).orElseThrow();
            assertThat(found.getQuiz(quizId)).isEmpty();
            assertThat(found.getQuizzes()).hasSize(1);
        }

        @Test
        void 없는_퀴즈면_QuizNotFoundException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");

            // when & then
            assertThatThrownBy(() -> quizService.deleteQuiz("owner-1", folder.getId(), "no-such-quiz"))
                    .isInstanceOf(kr.moondeuk.api.review.quiz.exception.QuizNotFoundException.class);
        }

        @Test
        void 타인의_폴더면_QuizFolderAccessDeniedException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            assertThatThrownBy(() -> quizService.deleteQuiz("stranger", folder.getId(), quizId))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
        }
    }

    static class InMemoryReviewCardRepository implements ReviewCardRepository {

        final Map<String, ReviewCard> store = new HashMap<>();

        @Override
        public ReviewCard save(ReviewCard card) {
            store.put(card.getQuizId(), card);
            return card;
        }

        @Override
        public boolean saveIfDueUnchanged(ReviewCard card, Instant expectedDueAt) {
            ReviewCard current = store.get(card.getQuizId());
            if (current == null || !current.getDueAt().equals(expectedDueAt)) {
                return false;
            }
            store.put(card.getQuizId(), card);
            return true;
        }

        @Override
        public Optional<ReviewCard> findByQuizId(String quizId) {
            return Optional.ofNullable(store.get(quizId));
        }

        @Override
        public List<ReviewCard> findAllByQuizIds(List<String> quizIds) {
            return quizIds.stream()
                    .map(store::get)
                    .filter(java.util.Objects::nonNull)
                    .toList();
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
        public java.util.List<QuizFolder> findAllByMemberId(String memberId) {
            return store.values().stream()
                    .filter(folder -> folder.isOwnedBy(memberId))
                    .toList();
        }
    }
}
