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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * DEV-609: 채점 동시 요청이 커넥션 풀을 교착시키지 않는지 확인하는 회귀 테스트.
 *
 * <p>부하테스트 A-2(2026-10-07)에서 채점 트랜잭션이 커넥션 1개를 쥔 채 push_schedule 갱신이
 * REQUIRES_NEW 로 두 번째 커넥션을 요구해, 풀 크기만큼 채점이 겹치면 전원이 서로를 기다리다
 * 타임아웃·500 으로 붕괴했다. 풀 2·획득 대기 1초로 좁힌 컨텍스트에서 서로 다른 카드 4건을 동시에
 * 채점한다 — 한 요청이 커넥션을 겹쳐 쥐면 push_schedule 갱신이 전부 실패(삼킴)해 예약이 남지 않거나,
 * 첫 커넥션 획득이 타임아웃돼 500 이 난다.
 */
class ReviewCompletionPoolContentionTest extends AbstractConcurrencyIntegrationTest {

    private static final int CONCURRENT_GRADINGS = 4;

    @DynamicPropertySource
    static void poolContentionProperties(DynamicPropertyRegistry registry) {
        // 풀은 베이스 기본(2) 그대로, 획득 대기만 1초 — 교착이 있으면 1초 안에 드러난다
        registry.add("spring.datasource.hikari.connection-timeout", () -> 1000);
    }

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    ReviewCardRepository reviewCardRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void 서로_다른_카드_동시_채점은_풀이_2개여도_전부_성공하고_푸시_예약이_남는다() throws Exception {
        // given — 한 회원의 채점 가능한(due 지난) 카드 4장
        String token = login("sub-pool-contention");
        String memberId = subjectOf(token);
        List<String> quizIds = seedDueCards(memberId, CONCURRENT_GRADINGS);

        // when — 4건 동시 발사 (barrier 동시 출발)
        List<Integer> statuses = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> failures = runConcurrently(quizIds, quizId -> statuses.add(
                mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                                .header("Authorization", "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"grade\":\"GOOD\"}"))
                        .andReturn().getResponse().getStatus()));

        // then — 전부 204, 채점 기록 4건, 푸시 예약은 유저당 1건이 살아 있어야 한다
        assertThat(failures).isEmpty();
        assertThat(statuses).hasSize(CONCURRENT_GRADINGS).containsOnly(204);
        Integer logCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM review_log WHERE quiz_id IN ("
                        + String.join(",", Collections.nCopies(quizIds.size(), "?")) + ")",
                Integer.class, quizIds.toArray());
        assertThat(logCount).isEqualTo(CONCURRENT_GRADINGS);
        Integer scheduleCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM push_schedule WHERE member_id = ?", Integer.class, memberId);
        assertThat(scheduleCount).isEqualTo(1);
    }

    private List<String> seedDueCards(String memberId, int count) {
        List<QuizCommand> commands = IntStream.range(0, count)
                .mapToObj(i -> new QuizCommand("q" + i, "a" + i,
                        List.of("a" + i, "b" + i, "c" + i, "d" + i)))
                .toList();
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더", commands).folder();
        quizFolderRepository.save(folder);
        Instant dueYesterday = Instant.now().minus(1, ChronoUnit.DAYS);
        List<String> quizIds = folder.getQuizzes().stream().map(q -> q.getId()).toList();
        for (String quizId : quizIds) {
            reviewCardRepository.save(ReviewCard.reconstitute(quizId, null, null,
                    ReviewCardState.LEARNING, dueYesterday, null));
        }
        return quizIds;
    }
}
