package kr.moondeuk.api.review;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import kr.moondeuk.api.support.AbstractConcurrencyIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * DEV-536: 같은 퀴즈 채점 요청이 동시에 들어오는 실사고 재현.
 *
 * <p>iOS 잠금화면 확장과 본체 앱이 공유 채점 큐를 각자 flush해 같은 채점이 2ms 간격으로
 * 도착했다. due-미래 검사(DEV-253)는 읽기 검사라 동시 요청을 못 거르고, 둘 다 채점을
 * 진행하다 push_schedule PK 중복이 커밋 시점에 터져 채점 전체가 롤백됐다(500).
 *
 * <p>푸시 예약 갱신은 컨트롤러가 채점 커밋 뒤 이어서 부르므로(DEV-609) API 경유로 검증한다.
 */
class ReviewCompletionConcurrencyTest extends AbstractConcurrencyIntegrationTest {

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    ReviewCardRepository reviewCardRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void 같은_퀴즈_동시_채점은_하나만_성공하고_나머지는_이미채점_409이며_기록은_1건이다() throws Exception {
        // given — due가 하루 지난(채점 가능한) 카드
        String token = login("sub-concurrent-grading");
        String memberId = subjectOf(token);
        String quizId = seedDueCard(memberId);

        // when — 두 요청 동시 발사 (barrier 동시 출발)
        List<Integer> statuses = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> failures = runConcurrently(2, () -> {
            try {
                statuses.add(mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                                .header("Authorization", "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"grade\":\"GOOD\"}"))
                        .andReturn().getResponse().getStatus());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        // then — 정확히 하나만 204, 다른 하나는 "이미 채점됨"(409)이어야 한다.
        // 사고 당시엔 push_schedule PK 중복(DataIntegrityViolation)이 올라와 500이었다.
        assertThat(failures).isEmpty();
        assertThat(statuses).containsExactlyInAnyOrder(204, 409);

        // 채점 기록은 정확히 1건 — 이중 채점(FSRS 2회 전진) 금지
        Integer logCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM review_log WHERE quiz_id = ?", Integer.class, quizId);
        assertThat(logCount).isEqualTo(1);

        // 성공한 채점의 푸시 예약은 살아 있어야 한다
        Integer scheduleCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM push_schedule WHERE member_id = ?", Integer.class, memberId);
        assertThat(scheduleCount).isEqualTo(1);
    }

    private String seedDueCard(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더",
                List.of(new QuizCommand("q", "a", List.of("a", "a-b2", "a-b3", "a-b4")))).folder();
        quizFolderRepository.save(folder);
        String quizId = folder.getQuizzes().get(0).getId();
        reviewCardRepository.save(ReviewCard.reconstitute(quizId, null, null,
                ReviewCardState.LEARNING, Instant.now().minus(1, ChronoUnit.DAYS), null));
        return quizId;
    }
}
