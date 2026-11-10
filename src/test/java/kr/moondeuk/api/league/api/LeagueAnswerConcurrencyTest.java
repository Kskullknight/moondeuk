package kr.moondeuk.api.league.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueParticipant;
import kr.moondeuk.api.league.repository.LeagueAttemptRepository;
import kr.moondeuk.api.league.repository.LeagueParticipantRepository;
import kr.moondeuk.api.league.repository.LeagueRepository;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.support.AbstractConcurrencyIntegrationTest;
import kr.moondeuk.api.support.QuizFolderFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

// 같은 문항에 동시 answer 2건 — league_attempt PK + INSERT IGNORE 로 하나만 200, 하나는 409 ALREADY_ANSWERED(이중 기록 없음).
class LeagueAnswerConcurrencyTest extends AbstractConcurrencyIntegrationTest {

    @Autowired QuizFolderRepository quizFolderRepository;
    @Autowired LeagueRepository leagueRepository;
    @Autowired LeagueParticipantRepository participantRepository;
    @Autowired LeagueAttemptRepository attemptRepository;

    @Test
    void 같은_문항_동시_answer_2건은_하나만_200() throws Exception {
        // given — 진행 중 리그·참가자
        String token = login("league-conc-" + UUID.randomUUID());
        String me = subjectOf(token);
        QuizFolder folder = QuizFolderFixtures.newFolder(UUID.randomUUID().toString(), "운영 폴더", 10);
        quizFolderRepository.save(folder);
        LocalDate today = LocalDate.now(League.KST);
        League league = League.reconstitute(UUID.randomUUID().toString(), "동시 리그", folder.getId(), "admin-fixture",
                LeagueJoinMode.PUBLIC, League.startOf(today), League.endOf(today.plusDays(1)), Instant.now());
        leagueRepository.save(league);
        participantRepository.save(LeagueParticipant.join(league.getId(), me, "나", Instant.now()));
        String quizId = folder.getQuizzes().get(0).getId();
        ConcurrentLinkedQueue<Integer> statuses = new ConcurrentLinkedQueue<>();

        // when — 같은 문항을 동시에 두 번
        List<Throwable> failures = runConcurrently(List.of(quizId, quizId), id -> statuses.add(
                mockMvc.perform(post("/api/leagues/" + league.getId() + "/quizzes/" + id + "/answer")
                                .header("Authorization", "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"selectedChoice\":\"x\",\"elapsedMs\":1000}"))
                        .andReturn().getResponse().getStatus()));

        // then
        assertThat(failures).isEmpty();
        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        assertThat(attemptRepository.findAttemptedQuizIds(league.getId(), me)).containsExactly(quizId);
        assertThat(attemptRepository.progress(league.getId(), me).solved()).isEqualTo(1);
    }
}
