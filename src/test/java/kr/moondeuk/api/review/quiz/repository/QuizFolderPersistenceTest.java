package kr.moondeuk.api.review.quiz.repository;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class QuizFolderPersistenceTest extends AbstractPersistenceTest {

    @Autowired
    QuizFolderRepository folderRepository;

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
        void 퀴즈의_출처_스냅샷이_저장되고_조회된다() {
            // DEV-373: 커맨드에 태깅된 출처가 퀴즈 컬럼(source_*)으로 왕복한다. 미태깅 커맨드는 null 유지.
            QuizFolder folder = QuizFolder.create("member-1", SourceType.NOTION, "file-1",
                    "출처 폴더", List.of(
                            new QuizCommand("q1", "a1", List.of("a1", "b", "c", "d"))
                                    .withSource("file-1", "운영체제 3장", SourceType.NOTION),
                            new QuizCommand("q2", "a2", List.of("a2", "b", "c", "d")))).folder();
            folderRepository.save(folder);
            em.flush();
            em.clear();

            QuizFolder found = folderRepository.findById(folder.getId()).orElseThrow();

            Quiz tagged = found.getQuiz(folder.getQuizzes().get(0).getId()).orElseThrow();
            assertThat(tagged.getSourceFileId()).isEqualTo("file-1");
            assertThat(tagged.getSourceName()).isEqualTo("운영체제 3장");
            assertThat(tagged.getSourceType()).isEqualTo(SourceType.NOTION);
            Quiz untagged = found.getQuiz(folder.getQuizzes().get(1).getId()).orElseThrow();
            assertThat(untagged.getSourceFileId()).isNull();
            assertThat(untagged.getSourceName()).isNull();
            assertThat(untagged.getSourceType()).isNull();
        }

        @Test
        void 퀴즈의_리포트_메타가_저장되고_조회된다() {
            // DEV-626: withReportMeta → withSource → draftToQuiz 경로로 topic_id·concept_id·evidence_sentence 가
            // 왕복한다(withSource 가 메타를 떨어뜨리지 않음). 미태깅 커맨드와 V18 이전 행은 null.
            String longSentence = "근".repeat(20_000); // TEXT 상한(65,535바이트) 안의 긴 근거 문장
            QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1",
                    "리포트 폴더", List.of(
                            new QuizCommand("q1", "a1", List.of("a1", "b", "c", "d"))
                                    .withReportMeta("topic-1", "concept-1", longSentence, List.of(3, 4))
                                    .withSource("file-1", "노트.pdf", SourceType.FILE),
                            new QuizCommand("q2", "a2", List.of("a2", "b", "c", "d")))).folder();
            folderRepository.save(folder);
            em.flush();
            em.clear();

            QuizFolder found = folderRepository.findById(folder.getId()).orElseThrow();

            Quiz tagged = found.getQuiz(folder.getQuizzes().get(0).getId()).orElseThrow();
            assertThat(tagged.getTopicId()).isEqualTo("topic-1");
            assertThat(tagged.getConceptId()).isEqualTo("concept-1");
            assertThat(tagged.getEvidenceSentence()).isEqualTo(longSentence);
            assertThat(tagged.getEvidencePages()).containsExactly(3, 4);
            assertThat(tagged.getSourceName()).isEqualTo("노트.pdf");
            Quiz untagged = found.getQuiz(folder.getQuizzes().get(1).getId()).orElseThrow();
            assertThat(untagged.getTopicId()).isNull();
            assertThat(untagged.getConceptId()).isNull();
            assertThat(untagged.getEvidenceSentence()).isNull();
            assertThat(untagged.getEvidencePages()).isNull();
        }

        @Test
        void 쪽_정보가_없는_근거는_빈_목록으로_왕복한다() {
            // DEV-628: md·txt 단계 경로는 쪽수가 없다 — 메타 없음(null)과 구분해 빈 목록으로 저장·복원한다
            QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1",
                    "md 폴더", List.of(new QuizCommand("q1", "a1", List.of("a1", "b", "c", "d"))
                            .withReportMeta("topic-1", "concept-1", "근거", List.of()))).folder();
            folderRepository.save(folder);
            em.flush();
            em.clear();

            Quiz quiz = folderRepository.findById(folder.getId()).orElseThrow().getQuizzes().get(0);

            assertThat(quiz.getEvidencePages()).isNotNull().isEmpty();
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
            assertThat(found.getSources()).hasSize(1);
            assertThat(found.getSources().get(0).sourceType()).isEqualTo(SourceType.FILE);
            assertThat(found.getSources().get(0).fileId()).isEqualTo("file-1");
            assertThat(found.getName()).isEqualTo("스프링 정리");
            assertThat(found.isActive()).isTrue();
            assertThat(found.getCreatedAt()).isNotNull();
            Quiz quiz = found.getQuizzes().get(0);
            assertThat(quiz.getFolderId()).isEqualTo(folder.getId());
            assertThat(quiz.isActive()).isTrue();
        }

        @Test
        void 퀴즈의_객관식_보기가_순서대로_저장되고_복원된다() {
            // given
            QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1",
                    "스프링 정리", List.of(new QuizCommand(
                            "격리 수준 중 Dirty Read를 막지 못하는 단계는?", "READ UNCOMMITTED",
                            List.of("READ UNCOMMITTED", "READ COMMITTED",
                                    "REPEATABLE READ", "SERIALIZABLE")))).folder();
            folderRepository.save(folder);
            em.flush();
            em.clear();

            // when
            QuizFolder found = folderRepository.findById(folder.getId()).orElseThrow();

            // then — 저장 시점 순서(생성 시 셔플됨, DEV-420) 그대로 복원되고, 정답이 보기 중 하나와 일치한다
            Quiz quiz = found.getQuizzes().get(0);
            assertThat(quiz.getChoices()).containsExactlyElementsOf(
                    folder.getQuizzes().get(0).getChoices());
            assertThat(quiz.getChoices()).containsExactlyInAnyOrder(
                    "READ UNCOMMITTED", "READ COMMITTED", "REPEATABLE READ", "SERIALIZABLE");
            assertThat(quiz.getAnswer()).isEqualTo("READ UNCOMMITTED");
        }

        @Test
        void 보기_없는_퀴즈는_빈_보기로_복원된다() {
            // given
            QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1",
                    "노트", List.of(new QuizCommand("q", "a"))).folder();
            folderRepository.save(folder);
            em.flush();
            em.clear();

            // when
            QuizFolder found = folderRepository.findById(folder.getId()).orElseThrow();

            // then
            assertThat(found.getQuizzes().get(0).getChoices()).isEmpty();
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
            folder.addQuiz(new QuizCommand("OOP란?", "객체 지향 프로그래밍",
                    List.of("객체 지향 프로그래밍", "절차 지향 프로그래밍", "함수형 프로그래밍", "논리형 프로그래밍")));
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
    class 리그_문제집 {

        QuizFolder leagueFolder(String memberId) {
            QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1",
                    "리그 문제집", List.of(new QuizCommand("q", "a"))).folder();
            folder.markAsLeagueFolder();
            return folder;
        }

        @Test
        void 소유자_조회와_목록에서는_없는_폴더처럼_숨고_리그_경로로만_읽힌다() {
            // given
            String memberId = java.util.UUID.randomUUID().toString();
            QuizFolder folder = leagueFolder(memberId);
            folderRepository.save(folder);
            em.flush();
            em.clear();

            // when & then
            assertThat(folderRepository.findById(folder.getId())).isEmpty();
            assertThat(folderRepository.findAllByMemberId(memberId)).isEmpty();
            assertThat(folderRepository.findIncludingLeagueById(folder.getId()))
                    .map(QuizFolder::isLeagueFolder).contains(true);
        }

        @Test
        void 일반_문제집으로_돌리면_재저장에_반영돼_소유자에게_보인다() {
            // given
            String memberId = java.util.UUID.randomUUID().toString();
            QuizFolder folder = leagueFolder(memberId);
            folderRepository.save(folder);
            em.flush();
            em.clear();

            // when
            QuizFolder loaded = folderRepository.findIncludingLeagueById(folder.getId()).orElseThrow();
            loaded.releaseFromLeague();
            folderRepository.save(loaded);
            em.flush();
            em.clear();

            // then
            assertThat(folderRepository.findById(folder.getId())).map(QuizFolder::isLeagueFolder).contains(false);
            assertThat(folderRepository.findAllByMemberId(memberId)).extracting(QuizFolder::getId)
                    .containsExactly(folder.getId());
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
    class 다중_소스 {

        @Test
        void 여러_소스를_가진_폴더가_소스_목록과_함께_왕복된다() {
            QuizFolder folder = QuizFolder.create("member-1", "묶음 폴더",
                    List.of(new QuizFolderSource("file-1", SourceType.FILE),
                            new QuizFolderSource("file-2", SourceType.FILE)),
                    List.of(new QuizCommand("q", "a"))).folder();
            folderRepository.save(folder);

            QuizFolder found = folderRepository.findById(folder.getId()).orElseThrow();
            assertThat(found.getSources())
                    .extracting(QuizFolderSource::fileId)
                    .containsExactlyInAnyOrder("file-1", "file-2");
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
}
