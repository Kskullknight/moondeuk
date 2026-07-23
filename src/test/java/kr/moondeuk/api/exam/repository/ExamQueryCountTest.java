package kr.moondeuk.api.exam.repository;

import kr.moondeuk.api.exam.domain.*;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import(ExamRepositoryImpl.class)
class ExamQueryCountTest {

    @Autowired ExamRepository repository;
    @Autowired TestEntityManager em;

    private static Exam sample(String owner, String tag) {
        return Exam.create(owner, 1, "시험-" + tag,
                List.of(
                        new SourceQuiz("q1-" + tag, "질문1", List.of("보기 A", "보기 B"), "보기 A", "출처1"),
                        new SourceQuiz("q2-" + tag, "질문2", List.of("보기 C", "보기 D"), "보기 D", "출처2")
                ), new DefaultShuffler());
    }

    /**
     * 목록 조회는 시험 수와 무관하게 상수 개의 쿼리로 끝나야 한다(N+1 회귀 방지).
     * 문항·보기 컬렉션은 @BatchSize로 IN 배치 로드되므로, 시험 N개라도
     * 시험 select 1 + 문항 배치 1 (+ 보기 배치)로 고정된다.
     * @BatchSize를 제거하면 시험 5개에서 statement가 1+5로 늘어 이 테스트가 깨진다.
     */
    @Test
    void 목록조회는_시험수와_무관하게_상수쿼리로_끝난다() {
        int examCount = 5;
        for (int i = 0; i < examCount; i++) {
            repository.save(sample("owner-1", "" + i));
        }
        em.flush();
        em.clear();

        Statistics stats = em.getEntityManager().getEntityManagerFactory()
                .unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        stats.clear();

        List<Exam> exams = repository.findByOwnerId("owner-1");
        int totalQuestions = exams.stream().mapToInt(e -> e.getQuestions().size()).sum();

        assertThat(exams).hasSize(examCount);
        assertThat(totalQuestions).isEqualTo(examCount * 2);
        // 시험 select 1 + 문항 배치 1 (+ 보기 배치 1) — N+1이면 1+5=6이 됨
        assertThat(stats.getPrepareStatementCount())
                .as("목록 조회 statement 수 (N+1 회귀 시 시험 수만큼 증가)")
                .isLessThanOrEqualTo(3);
    }
}
