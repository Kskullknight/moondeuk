package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.*;
import kr.moondeuk.api.exam.exception.EmptyExamCreationException;
import kr.moondeuk.api.exam.exception.ExamNotFoundException;
import kr.moondeuk.api.exam.exception.ExamNotCompletedException;
import kr.moondeuk.api.exam.repository.ExamRepository;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.*;

class ExamServiceTest {

    // --- 인메모리 fake repository ---
    static class FakeExamRepository implements ExamRepository {
        final Map<String, Exam> store = new LinkedHashMap<>();
        public Exam save(Exam e) { store.put(e.getId(), e); return e; }
        public Optional<Exam> findById(String id) { return Optional.ofNullable(store.get(id)); }
        public List<Exam> findByOwnerId(String ownerId) {
            return store.values().stream().filter(e -> e.getOwnerId().equals(ownerId)).toList();
        }
        public void deleteById(String id) { store.remove(id); }
    }

    // --- fake port ---
    static SourceQuizPort portReturning(List<String> folderNames, SourceQuiz... sourceQuizzes) {
        return (ownerId, folderIds) -> new SourceQuizPort.ExamSource(folderNames, List.of(sourceQuizzes));
    }

    private ExamService service(SourceQuizPort port, ExamRepository repo) {
        return new ExamService(repo, port, new DefaultShuffler());
    }

    private static SourceQuiz sourceQuiz(String id) {
        return new SourceQuiz(id, "q" + id, List.of("보기 A", "보기 B"), "보기 A", "src" + id);
    }

    @Test
    void 폴더선택으로_모의고사를_생성하고_저장한다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("CS 정리"), sourceQuiz("1"), sourceQuiz("2")), repo);

        Exam exam = svc.createExam("owner-1", List.of("f1"));

        assertThat(exam.getName()).isEqualTo("CS 정리 모의고사");
        assertThat(exam.getFolderCount()).isEqualTo(1);
        assertThat(exam.getQuestions()).hasSize(2);
        assertThat(repo.findById(exam.getId())).isPresent();
    }

    @Test
    void 활성퀴즈_0개면_생성_실패() {
        ExamService svc = service(portReturning(List.of("빈 폴더")), new FakeExamRepository());
        assertThatThrownBy(() -> svc.createExam("owner-1", List.of("f1")))
                .isInstanceOf(EmptyExamCreationException.class);
    }

    @Test
    void 폴더가_비면_생성_실패() {
        ExamService svc = service(portReturning(List.of("A"), sourceQuiz("1")), new FakeExamRepository());

        // null folderIds
        assertThatThrownBy(() -> svc.createExam("owner-1", null))
                .isInstanceOf(EmptyExamCreationException.class);

        // empty folderIds
        assertThatThrownBy(() -> svc.createExam("owner-1", List.of()))
                .isInstanceOf(EmptyExamCreationException.class);
    }

    @Test
    void 목록은_소유자의_모의고사만_반환한다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), sourceQuiz("1")), repo);
        Exam mine = svc.createExam("owner-1", List.of("f1"));
        svc.createExam("owner-2", List.of("f2"));

        List<Exam> list = svc.listExams("owner-1");

        assertThat(list).extracting(Exam::getId).containsExactly(mine.getId());
    }

    @Test
    void 다른소유자_모의고사_조회시_ExamNotFound() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), sourceQuiz("1")), repo);
        Exam other = svc.createExam("owner-2", List.of("f1"));

        assertThatThrownBy(() -> svc.getExam("owner-1", other.getId()))
                .isInstanceOf(ExamNotFoundException.class);
    }

    @Test
    void 없는_id_조회시_ExamNotFound() {
        ExamService svc = service(portReturning(List.of("A"), sourceQuiz("1")), new FakeExamRepository());
        assertThatThrownBy(() -> svc.getExam("owner-1", "nope"))
                .isInstanceOf(ExamNotFoundException.class);
    }

    @Test
    void 결과조회는_상태를_바꾸지_않는다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), sourceQuiz("1")), repo);
        Exam exam = svc.createExam("owner-1", List.of("f1"));

        svc.getResult("owner-1", exam.getId());

        assertThat(repo.findById(exam.getId()).get().getStatus())
                .isEqualTo(kr.moondeuk.api.exam.domain.ExamStatus.IN_PROGRESS);
    }

    @Test
    void 답안제출하면_저장되고_정답이면_correctCount에_반영된다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), sourceQuiz("1")), repo);
        Exam exam = svc.createExam("owner-1", List.of("f1"));
        String quizId = exam.getQuestions().get(0).getQuizId();

        AnswerFeedback feedback = svc.submitAnswer("owner-1", exam.getId(), quizId, "보기 A"); // 정답

        assertThat(feedback.correct()).isTrue();
        Exam saved = repo.findById(exam.getId()).get();
        assertThat(saved.answeredCount()).isEqualTo(1);
        assertThat(ExamResult.from(saved).correctCount()).isEqualTo(1);
    }

    @Test
    void 오답을_제출하면_incorrectCount에_반영된다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), sourceQuiz("1")), repo);
        Exam exam = svc.createExam("owner-1", List.of("f1"));
        String quizId = exam.getQuestions().get(0).getQuizId();

        AnswerFeedback feedback = svc.submitAnswer("owner-1", exam.getId(), quizId, "보기 B"); // 오답

        assertThat(feedback.correct()).isFalse();
        ExamResult r = ExamResult.from(repo.findById(exam.getId()).get());
        assertThat(r.correctCount()).isZero();
        assertThat(r.incorrectCount()).isEqualTo(1);
    }

    @Test
    void 재시작하면_초기화되어_저장된다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), sourceQuiz("1")), repo);
        Exam exam = svc.createExam("owner-1", List.of("f1"));
        svc.submitAnswer("owner-1", exam.getId(), exam.getQuestions().get(0).getQuizId(), "보기 A");

        svc.restartExam("owner-1", exam.getId());

        assertThat(repo.findById(exam.getId()).get().answeredCount()).isZero();
    }

    @Test
    void 삭제하면_목록에서_사라진다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), sourceQuiz("1")), repo);
        Exam exam = svc.createExam("owner-1", List.of("f1"));

        svc.deleteExam("owner-1", exam.getId());

        assertThat(repo.findById(exam.getId())).isEmpty();
    }

    @Test
    void 남의것_삭제시도_ExamNotFound_그리고_안지워진다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), sourceQuiz("1")), repo);
        Exam other = svc.createExam("owner-2", List.of("f1"));

        assertThatThrownBy(() -> svc.deleteExam("owner-1", other.getId()))
                .isInstanceOf(ExamNotFoundException.class);
        assertThat(repo.findById(other.getId())).isPresent();
    }

    @Test
    void 진행중_시험_복습조회는_ExamNotCompleted를_던진다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), sourceQuiz("1")), repo);
        Exam exam = svc.createExam("owner-1", List.of("f1"));

        assertThatThrownBy(() -> svc.getReview("owner-1", exam.getId()))
                .isInstanceOf(ExamNotCompletedException.class);
    }

    @Test
    void 완료된_시험_복습조회_성공() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), sourceQuiz("1")), repo);
        Exam exam = svc.createExam("owner-1", List.of("f1"));
        svc.submitAnswer("owner-1", exam.getId(), exam.getQuestions().get(0).getQuizId(), "보기 A");

        Exam result = svc.getReview("owner-1", exam.getId());

        assertThat(result.getId()).isEqualTo(exam.getId());
        assertThat(result.isCompleted()).isTrue();
    }
}
