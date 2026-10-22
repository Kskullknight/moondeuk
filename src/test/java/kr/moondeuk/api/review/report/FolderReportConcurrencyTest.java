package kr.moondeuk.api.review.report;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import kr.moondeuk.api.support.AbstractConcurrencyIntegrationTest;
import kr.moondeuk.api.support.RecordingReminderSender;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * DEV-631: 마지막 남은 퀴즈 여러 개가 동시에 채점돼도 folder_report는 정확히 1건.
 *
 * <p>완료 판정은 채점 커밋 뒤 별도 트랜잭션에서 돌므로, 동시 채점 중 가장 늦게 커밋한
 * 채점의 판정이 모든 기록을 보고 완료를 확정한다. 동시 시작은 uk(folder_id, cycle_no)가 막는다.
 */
class FolderReportConcurrencyTest extends AbstractConcurrencyIntegrationTest {

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    ReviewCardRepository reviewCardRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    RecordingReminderSender recordingSender;

    @Test
    void 동시_업로드에도_리포트는_정확히_1건만_생성된다() throws Exception {
        String token = login("sub-report-concurrent");
        String memberId = subjectOf(token);
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더", List.of(
                new QuizCommand("q1", "a1", List.of("a1", "b1", "c1", "d1")),
                new QuizCommand("q2", "a2", List.of("a2", "b2", "c2", "d2")))).folder();
        quizFolderRepository.save(folder);
        folder.getQuizzes().forEach(quiz -> reviewCardRepository.save(ReviewCard.reconstitute(
                quiz.getId(), null, null, ReviewCardState.LEARNING,
                Instant.now().minus(1, ChronoUnit.DAYS), null)));

        List<String> quizIds = folder.getQuizzes().stream().map(q -> q.getId()).toList();
        AtomicInteger next = new AtomicInteger();
        List<Integer> statuses = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> failures = runConcurrently(2, () -> {
            String quizId = quizIds.get(next.getAndIncrement());
            try {
                // 회독 풀이(attempt) 동시 채점 — 완료 판정은 attempt 기록만 센다(DEV-649)
                statuses.add(mockMvc.perform(post("/api/reviews/cards/" + quizId + "/attempt")
                                .header("Authorization", "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"grade\":\"GOOD\",\"source\":\"APP\"}"))
                        .andReturn().getResponse().getStatus());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        assertThat(failures).isEmpty();
        assertThat(statuses).containsExactly(204, 204);

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT completed_at FROM folder_report WHERE folder_id = ?", folder.getId());
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("completed_at")).isNotNull();
    }

    // DEV-632: 두 채점의 판정이 모두 완료를 보더라도 완료 전이(completed_at IS NULL → 값)는 한 번이라 푸시도 한 번.
    @Test
    void 마지막_퀴즈들이_동시에_풀려도_완료_알림은_한번만_보낸다() throws Exception {
        recordingSender.reset();
        String token = login("sub-report-push-concurrent");
        String memberId = subjectOf(token);
        mockMvc.perform(post("/api/push/tokens")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"platform\":\"ANDROID\",\"kind\":\"FCM\",\"token\":\"tok-" + UUID.randomUUID() + "\"}"));
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더", List.of(
                new QuizCommand("q1", "a1", List.of("a1", "b1", "c1", "d1")),
                new QuizCommand("q2", "a2", List.of("a2", "b2", "c2", "d2")))).folder();
        quizFolderRepository.save(folder);
        folder.getQuizzes().forEach(quiz -> reviewCardRepository.save(ReviewCard.reconstitute(
                quiz.getId(), null, null, ReviewCardState.LEARNING,
                Instant.now().minus(1, ChronoUnit.DAYS), null)));

        List<String> quizIds = folder.getQuizzes().stream().map(q -> q.getId()).toList();
        AtomicInteger next = new AtomicInteger();
        List<Throwable> failures = runConcurrently(2, () -> {
            String quizId = quizIds.get(next.getAndIncrement());
            try {
                mockMvc.perform(post("/api/reviews/cards/" + quizId + "/attempt")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grade\":\"GOOD\",\"source\":\"APP\"}"));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        assertThat(failures).isEmpty();
        assertThat(recordingSender.sendCountTo(memberId)).isEqualTo(1);
    }
}
