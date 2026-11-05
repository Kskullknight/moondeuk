package kr.moondeuk.api.league.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import kr.moondeuk.api.league.repository.LeagueFolderReader.LeagueFolder;
import kr.moondeuk.api.league.repository.LeagueFolderReader.LeagueQuiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

// 리그 폴더 읽기(스펙 D2·§11): 운영 계정 폴더를 소유자 검사 없이 읽기 전용으로 — 활성 퀴즈와 정답 텍스트만.
class LeagueFolderReaderImplTest extends AbstractPersistenceTest {

    @Autowired
    LeagueFolderReader reader;
    @Autowired
    QuizFolderRepository quizFolderRepository;
    @Autowired
    TestEntityManager em;

    private QuizFolder seed() {
        List<QuizCommand> commands = List.of(
                new QuizCommand("q0", "b0", List.of("a0", "b0", "c0"), "file-1", "자료.pdf", SourceType.FILE),
                new QuizCommand("q1", "a1", List.of("a1", "b1", "c1"), "file-1", "자료.pdf", SourceType.FILE),
                new QuizCommand("q2", "a2", List.of("a2", "b2", "c2"), "file-1", "자료.pdf", SourceType.FILE));
        QuizFolder folder = QuizFolder.create("operator", SourceType.FILE, "file-1", "운영 폴더", commands).folder();
        quizFolderRepository.save(folder);
        return folder;
    }

    @Nested
    class 읽기 {
        @Test
        void 활성_퀴즈만_정답_텍스트와_함께_읽는다() {
            // given — 3개 중 1개 소프트 삭제
            QuizFolder folder = seed();
            String removed = folder.getQuizzes().get(2).getId();
            folder.removeQuiz(removed);
            quizFolderRepository.save(folder);
            em.flush();
            em.clear();

            // when
            LeagueFolder read = reader.find(folder.getId()).orElseThrow();

            // then
            assertThat(read.folderId()).isEqualTo(folder.getId());
            assertThat(read.name()).isEqualTo("운영 폴더");
            assertThat(read.active()).isTrue();
            assertThat(read.activeQuizzes()).hasSize(2).extracting(LeagueQuiz::quizId).doesNotContain(removed);
            LeagueQuiz q0 = read.activeQuizzes().stream().filter(q -> q.question().equals("q0")).findFirst().orElseThrow();
            assertThat(q0.answer()).isEqualTo("b0");
            assertThat(q0.choices()).containsExactlyInAnyOrder("a0", "b0", "c0").contains(q0.answer()); // 저장 순서(생성 시 섞임)
            assertThat(q0.sourceName()).isEqualTo("자료.pdf");
            assertThat(q0.sourceType()).isEqualTo(SourceType.FILE);
        }

        @Test
        void 삭제된_폴더는_empty() {
            // given
            QuizFolder folder = seed();
            quizFolderRepository.delete(folder);
            em.flush();
            em.clear();

            // when & then
            assertThat(reader.find(folder.getId())).isEmpty();
            assertThat(reader.find("ghost-folder")).isEmpty();
        }

        @Test
        void 리그_문제집도_읽고_폴더가_없는_생성_중_리그는_empty() {
            // given — 소유자 경로(findById)에서는 숨겨지는 폴더(리그 v3)
            QuizFolder folder = QuizFolder.create("creator", SourceType.FILE, "file-1", "리그 문제집",
                    List.of(new QuizCommand("q0", "a0", List.of("a0", "b0"), "file-1", "자료.pdf", SourceType.FILE))).folder();
            folder.markAsLeagueFolder();
            quizFolderRepository.save(folder);
            em.flush();
            em.clear();

            // when & then
            assertThat(reader.find(folder.getId())).map(LeagueFolder::quizCount).contains(1);
            assertThat(quizFolderRepository.findById(folder.getId())).isEmpty();
            assertThat(reader.find(null)).isEmpty();
        }
    }

    @Nested
    class 채점 {
        @Test
        void isCorrect_는_null과_불일치를_오답으로() {
            // given
            LeagueQuiz quiz = new LeagueQuiz("quiz-1", "q", "b0", List.of("a0", "b0"), null, null);

            // when & then
            assertThat(quiz.isCorrect("b0")).isTrue();
            assertThat(quiz.isCorrect("a0")).isFalse();
            assertThat(quiz.isCorrect(null)).isFalse();
            assertThat(quiz.isCorrect("b0 ")).isFalse();
        }
    }
}
