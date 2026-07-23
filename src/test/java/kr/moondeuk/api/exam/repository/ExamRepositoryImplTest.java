package kr.moondeuk.api.exam.repository;

import kr.moondeuk.api.exam.domain.*;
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
@Import(ExamRepositoryImpl.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ExamRepositoryImplTest extends AbstractIntegrationTest {

    @Autowired ExamRepository repository;
    @Autowired TestEntityManager em;

    private static Exam sample(String owner) {
        return Exam.create(owner, 1, "테스트 모의고사",
                List.of(new QuizSnapshot("q1", "질문", List.of("보기 A", "보기 B"), "보기 A", "출처")),
                new DefaultShuffler());
    }

    private static Exam sampleWithTwoQuestions(String owner) {
        return Exam.create(owner, 1, "문항2 모의고사",
                List.of(
                        new QuizSnapshot("q1", "질문1", List.of("보기 A", "보기 B"), "보기 A", "출처1"),
                        new QuizSnapshot("q2", "질문2", List.of("보기 C", "보기 D"), "보기 D", "출처2")
                ), new DefaultShuffler());
    }

    @Test
    void 저장후_id로_조회하면_문항까지_복원된다() {
        Exam saved = repository.save(sample("owner-1"));

        Optional<Exam> found = repository.findById(saved.getId());

        assertThat(found).isPresent();
        Exam e = found.get();
        assertThat(e.getOwnerId()).isEqualTo("owner-1");
        assertThat(e.getName()).isEqualTo("테스트 모의고사");
        assertThat(e.getStatus()).isEqualTo(ExamStatus.IN_PROGRESS);
        assertThat(e.getQuestions()).hasSize(1);
        assertThat(e.getQuestions().get(0).getQuizId()).isEqualTo("q1");
        assertThat(e.getQuestions().get(0).getChoices()).containsExactly("보기 A", "보기 B");
        assertThat(e.getQuestions().get(0).getAnswer()).isEqualTo("보기 A");
    }

    @Test
    void 소유자별_조회() {
        repository.save(sample("owner-1"));
        repository.save(sample("owner-2"));
        assertThat(repository.findByOwnerId("owner-1")).hasSize(1);
    }

    @Test
    void 저장된_모의고사를_재조회해_채점하고_재저장하면_선택이_반영되고_문항행수는_그대로다() {
        // given: 2문항 모의고사 저장
        Exam saved = repository.save(sampleWithTwoQuestions("owner-1"));
        em.flush();
        em.clear();

        // when: 도메인으로 로드 → 첫 번째 문항 답안 선택 → 재저장
        Exam loaded = repository.findById(saved.getId()).orElseThrow();
        ExamQuestion firstQ = loaded.getQuestions().get(0);
        String firstQuizId = firstQ.getQuizId();
        String chosen = firstQ.getChoices().get(0);
        loaded.answer(firstQuizId, chosen);
        repository.save(loaded);
        em.flush();
        em.clear();

        // then: 재조회 시 선택 반영, choices도 round-trip, 문항 행 수 불변(reinsert 없음)
        Exam reloaded = repository.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.answeredCount()).isEqualTo(1);
        ExamQuestion reloadedFirst = reloaded.getQuestions().stream()
                .filter(q -> q.getQuizId().equals(firstQuizId))
                .findFirst().orElseThrow();
        assertThat(reloadedFirst.getSelectedChoice()).isEqualTo(chosen);
        assertThat(reloadedFirst.getChoices()).isEqualTo(firstQ.getChoices()); // ElementCollection round-trip

        Long rowCount = em.getEntityManager()
                .createQuery("select count(q) from ExamQuestionJpaEntity q", Long.class)
                .getSingleResult();
        assertThat(rowCount).isEqualTo(2); // 행 수 그대로 — delete+reinsert 없음
    }

    @Test
    void 삭제시_문항도_연쇄삭제된다() {
        Exam saved = repository.save(sampleWithTwoQuestions("owner-1"));
        em.flush();
        em.clear();

        Long beforeCount = em.getEntityManager()
                .createQuery("select count(q) from ExamQuestionJpaEntity q", Long.class)
                .getSingleResult();
        assertThat(beforeCount).isEqualTo(2);

        repository.deleteById(saved.getId());
        em.flush();
        em.clear();

        assertThat(repository.findById(saved.getId())).isEmpty();

        Long afterCount = em.getEntityManager()
                .createQuery("select count(q) from ExamQuestionJpaEntity q", Long.class)
                .getSingleResult();
        assertThat(afterCount).isEqualTo(0);
    }
}
