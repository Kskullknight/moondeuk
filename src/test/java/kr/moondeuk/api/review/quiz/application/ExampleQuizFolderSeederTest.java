package kr.moondeuk.api.review.quiz.application;

import kr.moondeuk.api.member.application.MemberRegisteredEvent;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class ExampleQuizFolderSeederTest {

    InMemoryQuizFolderRepository folderRepository = new InMemoryQuizFolderRepository();
    InMemoryReviewCardRepository cardRepository = new InMemoryReviewCardRepository();
    ExampleQuizFolderSeeder seeder = new ExampleQuizFolderSeeder(
            folderRepository, new ReviewCardService(cardRepository));

    @Test
    void 가입_이벤트가_오면_예시_폴더와_5문항을_시드한다() {
        // when
        seeder.onMemberRegistered(new MemberRegisteredEvent("member-1"));

        // then
        List<QuizFolder> folders = folderRepository.findAllByMemberId("member-1");
        assertThat(folders).hasSize(1);
        QuizFolder folder = folders.get(0);
        assertThat(folder.getName()).isEqualTo("문득 사용법");
        assertThat(folder.isExample()).isTrue();
        assertThat(folder.isActive()).isTrue();
        assertThat(folder.getQuizzes()).hasSize(5);
    }

    @Test
    void 시드된_모든_퀴즈에_즉시_due_복습_카드가_생긴다() {
        // given
        Instant before = Instant.now();

        // when
        seeder.onMemberRegistered(new MemberRegisteredEvent("member-1"));

        // then
        QuizFolder folder = folderRepository.findAllByMemberId("member-1").get(0);
        for (Quiz quiz : folder.getQuizzes()) {
            ReviewCard card = cardRepository.findByQuizId(quiz.getId()).orElseThrow();
            assertThat(card.getDueAt()).isBeforeOrEqualTo(Instant.now());
            assertThat(card.getDueAt()).isAfterOrEqualTo(before.minusSeconds(1));
        }
    }

    @Test
    void 예시_문항은_전부_유효한_객관식이다() {
        // 콘텐츠 상수가 검증(보기 4개·정답 포함·중복 없음)을 계속 지키는지 고정한다.
        for (QuizCommand command : ExampleQuizFolderSeeder.EXAMPLE_QUIZZES) {
            assertThat(command.isValid()).isTrue();
            assertThat(command.hasValidChoices()).isTrue();
            assertThat(command.choices()).hasSize(4);
        }
    }

    @Test
    void 다른_이벤트로_같은_회원이_다시_오지_않는_한_시드는_1회다() {
        // 이벤트는 신규 가입에서만 발행된다(AuthService) — 여기서는 이벤트당 1폴더임만 고정.
        seeder.onMemberRegistered(new MemberRegisteredEvent("member-1"));
        seeder.onMemberRegistered(new MemberRegisteredEvent("member-2"));

        assertThat(folderRepository.findAllByMemberId("member-1")).hasSize(1);
        assertThat(folderRepository.findAllByMemberId("member-2")).hasSize(1);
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

        @Override
        public List<QuizFolder> findAllByMemberId(String memberId) {
            return store.values().stream()
                    .filter(folder -> folder.isOwnedBy(memberId))
                    .toList();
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
}
