package kr.moondeuk.api.review.quiz.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 생성 중 폴더의 영속(DEV-694) — 큐 워커는 폴더 애그리거트를 다시 저장하지 않는다(메모리에 없는 문항을 soft delete 하므로).
// 문항은 appendQuizzes 로 행만 추가하고, 이름·소스·생성 중 표식은 조건부 UPDATE 로 바꾼다.
class QuizFolderGeneratingPersistenceTest extends AbstractPersistenceTest {

    @Autowired
    QuizFolderRepository repository;

    @Autowired
    GeneratingFolderRepository generating;

    @Autowired
    TestEntityManager em;

    private QuizFolder generatingFolder() {
        QuizFolder folder = QuizFolder.createEmpty("member-1", "1주차",
                List.of(new QuizFolderSource("file-1", SourceType.FILE), new QuizFolderSource("file-2", SourceType.FILE)),
                "job-1");
        repository.save(folder);
        em.flush();
        em.clear();
        return folder;
    }

    private static Quiz quiz(String folderId, String question, String topicId) {
        QuizCommand command = new QuizCommand(question, "정답", List.of("정답", "오답1", "오답2"))
                .withReportMeta(topicId, "concept-" + topicId, "근거 문장", List.of(3, 4))
                .withSource("file-1", "노트.pdf", SourceType.FILE);
        return QuizFolder.draftToQuiz(command, folderId, Instant.parse("2026-11-03T00:00:00Z"));
    }

    @Nested
    class 생성_중_폴더 {

        @Test
        void 문항_없는_생성_중_폴더를_저장하고_목록에서도_보인다() {
            // given
            QuizFolder folder = generatingFolder();

            // when
            QuizFolder found = repository.findById(folder.getId()).orElseThrow();

            // then
            assertThat(found.isGenerating()).isTrue();
            assertThat(found.getGeneratingJobId()).isEqualTo("job-1");
            assertThat(found.getQuizzes()).isEmpty();
            assertThat(repository.findAllByMemberId("member-1")).extracting(QuizFolder::getId)
                    .containsExactly(folder.getId());
        }

        @Test
        void 애그리거트를_다시_저장해도_생성_중_표식은_그대로다() {
            // given
            QuizFolder folder = generatingFolder();
            QuizFolder loaded = repository.findById(folder.getId()).orElseThrow();

            // when
            repository.save(loaded);
            em.flush();
            em.clear();

            // then
            assertThat(repository.findById(folder.getId()).orElseThrow().getGeneratingJobId()).isEqualTo("job-1");
        }
    }

    @Nested
    class 문항_추가 {

        @Test
        void 묶음마다_문항_행만_추가하고_보기_순서와_리포트_메타를_그대로_남긴다() {
            // given
            QuizFolder folder = generatingFolder();
            Quiz first = quiz(folder.getId(), "세포란?", "t1");
            Quiz second = quiz(folder.getId(), "핵이란?", "t2");

            // when
            generating.appendQuizzes(folder.getId(), List.of(first));
            generating.appendQuizzes(folder.getId(), List.of(second));
            em.flush();
            em.clear();

            // then
            List<Quiz> quizzes = repository.findById(folder.getId()).orElseThrow().getQuizzes();
            assertThat(quizzes).extracting(Quiz::getId).containsExactlyInAnyOrder(first.getId(), second.getId());
            Quiz saved = quizzes.stream().filter(q -> q.getId().equals(first.getId())).findFirst().orElseThrow();
            assertThat(saved.getChoices()).containsExactlyElementsOf(first.getChoices());
            assertThat(saved.getAnswerNumber()).isEqualTo(first.getAnswerNumber());
            assertThat(saved.isActive()).isTrue();
            assertThat(saved)
                    .extracting(Quiz::getTopicId, Quiz::getConceptId, Quiz::getEvidenceSentence, Quiz::getEvidencePages,
                            Quiz::getSourceFileId, Quiz::getSourceName, Quiz::getSourceType)
                    .containsExactly("t1", "concept-t1", "근거 문장", List.of(3, 4), "file-1", "노트.pdf", SourceType.FILE);
        }
    }

    @Nested
    class 마무리 {

        @Test
        void 생성_중_해제는_그_잡일_때만_한_번_된다() {
            // given
            QuizFolder folder = generatingFolder();

            // when
            boolean other = generating.releaseGenerating(folder.getId(), "job-other");
            boolean released = generating.releaseGenerating(folder.getId(), "job-1");
            boolean again = generating.releaseGenerating(folder.getId(), "job-1");
            em.clear();

            // then
            assertThat(other).isFalse();
            assertThat(released).isTrue();
            assertThat(again).isFalse();
            assertThat(repository.findById(folder.getId()).orElseThrow().isGenerating()).isFalse();
        }

        @Test
        void 이름을_바꾸고_실패한_파일의_소스를_뺀다() {
            // given
            QuizFolder folder = generatingFolder();

            // when
            generating.rename(folder.getId(), "AI 제목");
            generating.removeSources(folder.getId(), List.of("file-2"));
            em.clear();

            // then
            QuizFolder found = repository.findById(folder.getId()).orElseThrow();
            assertThat(found.getName()).isEqualTo("AI 제목");
            assertThat(found.getSources()).extracting(QuizFolderSource::fileId, QuizFolderSource::sourceType)
                    .containsExactly(tuple("file-1", SourceType.FILE));
        }

        @Test
        void 뺄_소스가_없으면_아무것도_하지_않는다() {
            // given
            QuizFolder folder = generatingFolder();

            // when
            generating.removeSources(folder.getId(), List.of());
            em.clear();

            // then
            assertThat(repository.findById(folder.getId()).orElseThrow().getSources()).hasSize(2);
        }
    }
}
