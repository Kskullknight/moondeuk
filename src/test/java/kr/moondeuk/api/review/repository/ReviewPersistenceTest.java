package kr.moondeuk.api.review.repository;

import kr.moondeuk.api.review.domain.Quiz;
import kr.moondeuk.api.review.domain.QuizCommand;
import kr.moondeuk.api.review.domain.QuizFolder;
import kr.moondeuk.api.review.domain.QuizGenerationJob;
import kr.moondeuk.api.review.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.domain.SourceType;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import({QuizFolderRepositoryImpl.class, QuizGenerationJobRepositoryImpl.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ReviewPersistenceTest extends AbstractIntegrationTest {

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @Autowired
    TestEntityManager em;

    @Nested
    class 폴더_저장과_조회 {

        @Test
        void 폴더를_저장하면_퀴즈도_함께_저장된다() {
            // given
            QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1",
                    "스프링 정리", List.of(
                            new QuizCommand("DDD란?", "도메인 주도 설계"),
                            new QuizCommand("TDD란?", "테스트 주도 개발"))).folder();

            // when
            folderRepository.save(folder);

            // then
            Optional<QuizFolder> found = folderRepository.findById(folder.getId());
            assertThat(found).isPresent();
            assertThat(found.get().getQuizzes()).hasSize(2);
            assertThat(found.get().getQuizzes())
                    .extracting(Quiz::getQuestion)
                    .containsExactlyInAnyOrder("DDD란?", "TDD란?");
        }

        @Test
        void 조회한_폴더는_도메인_상태가_온전히_복원된다() {
            // given
            QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1",
                    "스프링 정리", List.of(new QuizCommand("DDD란?", "도메인 주도 설계"))).folder();
            folderRepository.save(folder);

            // when
            QuizFolder found = folderRepository.findById(folder.getId()).orElseThrow();

            // then
            assertThat(found.getMemberId()).isEqualTo("member-1");
            assertThat(found.getSourceType()).isEqualTo(SourceType.FILE);
            assertThat(found.getFileId()).isEqualTo("file-1");
            assertThat(found.getName()).isEqualTo("스프링 정리");
            assertThat(found.isActive()).isTrue();
            assertThat(found.getCreatedAt()).isNotNull();
            Quiz quiz = found.getQuizzes().get(0);
            assertThat(quiz.getFolderId()).isEqualTo(folder.getId());
            assertThat(quiz.isActive()).isTrue();
        }
    }

    @Nested
    class 폴더_재저장 {

        private QuizFolder savedFolder() {
            QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1",
                    "노트", List.of(
                            new QuizCommand("DDD란?", "도메인 주도 설계"),
                            new QuizCommand("TDD란?", "테스트 주도 개발"))).folder();
            folderRepository.save(folder);
            return folderRepository.findById(folder.getId()).orElseThrow();
        }

        @Test
        void 퀴즈_수정이_재저장에_반영된다() {
            // given
            QuizFolder folder = savedFolder();
            String quizId = folder.getQuizzes().get(0).getId();

            // when
            folder.editQuizQuestion(quizId, "OOP란?");
            folderRepository.save(folder);

            // then
            QuizFolder found = folderRepository.findById(folder.getId()).orElseThrow();
            assertThat(found.getQuiz(quizId).orElseThrow().getQuestion()).isEqualTo("OOP란?");
            assertThat(found.getQuizzes()).hasSize(2);
        }

        @Test
        void 퀴즈_추가가_재저장에_반영된다() {
            // given
            QuizFolder folder = savedFolder();

            // when
            folder.addQuiz(new QuizCommand("OOP란?", "객체 지향 프로그래밍"));
            folderRepository.save(folder);

            // then
            QuizFolder found = folderRepository.findById(folder.getId()).orElseThrow();
            assertThat(found.getQuizzes()).hasSize(3);
            assertThat(found.getQuizzes())
                    .extracting(Quiz::getQuestion)
                    .contains("OOP란?");
        }

        @Test
        void 퀴즈_삭제가_재저장에_반영된다() {
            // given
            QuizFolder folder = savedFolder();
            String removedId = folder.getQuizzes().get(0).getId();

            // when
            folder.removeQuiz(removedId);
            folderRepository.save(folder);

            // then
            QuizFolder found = folderRepository.findById(folder.getId()).orElseThrow();
            assertThat(found.getQuizzes()).hasSize(1);
            assertThat(found.getQuiz(removedId)).isEmpty();
        }

        @Test
        void 폴더_비활성화_전파가_재저장에_반영된다() {
            // given
            QuizFolder folder = savedFolder();

            // when
            folder.deactivate();
            folderRepository.save(folder);

            // then
            QuizFolder found = folderRepository.findById(folder.getId()).orElseThrow();
            assertThat(found.isActive()).isFalse();
            assertThat(found.getQuizzes()).allSatisfy(quiz -> assertThat(quiz.isActive()).isFalse());
        }

        @Test
        void 퀴즈_삭제는_soft_delete로_행을_보존한다() {
            // given
            QuizFolder folder = savedFolder();
            String removedId = folder.getQuizzes().get(0).getId();

            // when
            folder.removeQuiz(removedId);
            folderRepository.save(folder);
            em.flush();
            em.clear();

            // then - 행은 남고 is_deleted만 true (복습 이력 보존, FR-QUIZ-11)
            QuizJpaEntity row = em.find(QuizJpaEntity.class, removedId);
            assertThat(row).isNotNull();
            assertThat(row.deleted).isTrue();
        }
    }

    @Nested
    class 폴더_목록_조회 {

        @Test
        void 내_폴더를_최근_수정순으로_반환하고_삭제된_폴더는_제외한다() {
            // given
            QuizFolder first = QuizFolder.create("member-1", SourceType.FILE, "file-1",
                    "먼저 만든 폴더", List.of(new QuizCommand("q", "a"))).folder();
            folderRepository.save(first);
            QuizFolder second = QuizFolder.create("member-1", SourceType.FILE, "file-2",
                    "나중 폴더", List.of(new QuizCommand("q", "a"), new QuizCommand("q2", "a2"))).folder();
            folderRepository.save(second);
            QuizFolder removed = QuizFolder.create("member-1", SourceType.FILE, "file-3",
                    "삭제될 폴더", List.of(new QuizCommand("q", "a"))).folder();
            folderRepository.save(removed);
            folderRepository.delete(removed);
            QuizFolder others = QuizFolder.create("member-2", SourceType.FILE, "file-4",
                    "타인 폴더", List.of(new QuizCommand("q", "a"))).folder();
            folderRepository.save(others);

            // when
            List<QuizFolder> folders = folderRepository.findAllByMemberId("member-1");

            // then — 삭제·타인 폴더 제외
            assertThat(folders).extracting(QuizFolder::getId)
                    .containsExactlyInAnyOrder(first.getId(), second.getId());
        }

        @Test
        void 목록의_퀴즈_수는_삭제된_퀴즈를_제외한다() {
            // given
            QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1",
                    "노트", List.of(new QuizCommand("q1", "a1"), new QuizCommand("q2", "a2"))).folder();
            folderRepository.save(folder);
            folder.removeQuiz(folder.getQuizzes().get(0).getId());
            folderRepository.save(folder);

            // when
            List<QuizFolder> folders = folderRepository.findAllByMemberId("member-1");

            // then
            assertThat(folders.get(0).getQuizzes()).hasSize(1);
        }
    }

    @Nested
    class 폴더_삭제 {

        @Test
        void 폴더를_삭제하면_조회되지_않는다() {
            // given
            QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1",
                    "노트", List.of(new QuizCommand("q", "a"))).folder();
            folderRepository.save(folder);

            // when
            folderRepository.delete(folder);

            // then
            assertThat(folderRepository.findById(folder.getId())).isEmpty();
        }

        @Test
        void 폴더_삭제는_soft_delete로_폴더와_퀴즈_행을_보존한다() {
            // given
            QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1",
                    "노트", List.of(new QuizCommand("q1", "a1"), new QuizCommand("q2", "a2"))).folder();
            folderRepository.save(folder);
            List<String> quizIds = folder.getQuizzes().stream().map(Quiz::getId).toList();

            // when
            folderRepository.delete(folder);
            em.flush();
            em.clear();

            // then - 폴더·퀴즈 행 모두 남고 is_deleted만 true (복습 이력 보존, FR-QUIZ-13/NFR-08)
            QuizFolderJpaEntity folderRow = em.find(QuizFolderJpaEntity.class, folder.getId());
            assertThat(folderRow).isNotNull();
            assertThat(folderRow.deleted).isTrue();
            for (String quizId : quizIds) {
                QuizJpaEntity quizRow = em.find(QuizJpaEntity.class, quizId);
                assertThat(quizRow).isNotNull();
                assertThat(quizRow.deleted).isTrue();
            }
        }
    }

    @Nested
    class 잡_저장과_정리 {

        @Test
        void 잡을_저장하고_조회한다() {
            // given
            QuizGenerationJob job = QuizGenerationJob.start("member-1", SourceType.FILE,"notion-page-1");

            // when
            jobRepository.save(job);

            // then
            assertThat(jobRepository.findById(job.getId())).isPresent();
        }

        @Test
        void 잡_상태_변경을_저장하면_조회에_반영된다() {
            // given
            QuizGenerationJob job = QuizGenerationJob.start("member-1", SourceType.FILE,"notion-page-1");
            jobRepository.save(job);

            // when
            job.run();
            job.succeed("folder-1");
            jobRepository.save(job);

            // then
            QuizGenerationJob found = jobRepository.findById(job.getId()).orElseThrow();
            assertThat(found.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(found.getProgress()).isEqualTo(100);
            assertThat(found.getFolderId()).isEqualTo("folder-1");
        }

        @Test
        void 끝나지_않은_잡을_전부_FAILED로_정리한다() {
            // given
            QuizGenerationJob pending = jobRepository.save(
                    QuizGenerationJob.start("member-1", SourceType.FILE,"page-1"));
            QuizGenerationJob running = QuizGenerationJob.start("member-1", SourceType.FILE,"page-2");
            running.run();
            jobRepository.save(running);
            QuizGenerationJob succeeded = QuizGenerationJob.start("member-1", SourceType.FILE,"page-3");
            succeeded.run();
            succeeded.succeed("folder-1");
            jobRepository.save(succeeded);

            // when
            jobRepository.markAllUnfinishedAsFailed();

            // then
            assertThat(jobRepository.findById(pending.getId()).orElseThrow().getStatus())
                    .isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(jobRepository.findById(running.getId()).orElseThrow().getStatus())
                    .isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(jobRepository.findById(succeeded.getId()).orElseThrow().getStatus())
                    .isEqualTo(QuizGenerationStatus.SUCCEEDED);
        }
    }
}
