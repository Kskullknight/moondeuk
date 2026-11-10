package kr.moondeuk.api.league.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueAttempt;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueParticipant;
import kr.moondeuk.api.league.repository.LeagueAttemptRepository;
import kr.moondeuk.api.league.repository.LeagueFolderReader;
import kr.moondeuk.api.league.repository.LeagueFolderReader.LeagueQuiz;
import kr.moondeuk.api.league.repository.LeagueParticipantRepository;
import kr.moondeuk.api.league.repository.LeagueRepository;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.QuizFolderFixtures;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

// 앱 리그 API(리그 v2): 목록·상세·참가(시작 전만)·남은 문제·채점(elapsedMs)·순위(정답률 = 맞힌 수 ÷ 전체 문제 수, 실시간).
class LeagueApiIntegrationTest extends AbstractApiIntegrationTest {

    static final int QUIZ_COUNT = 10;

    @Autowired
    QuizFolderRepository quizFolderRepository;
    @Autowired
    LeagueRepository leagueRepository;
    @Autowired
    LeagueAttemptRepository attemptRepository;
    @Autowired
    LeagueParticipantRepository participantRepository;
    @Autowired
    LeagueFolderReader folderReader;
    @Autowired
    JdbcTemplate jdbcTemplate;

    static LocalDate today() {
        return LocalDate.now(League.KST);
    }

    /** 운영 폴더 소유자(실 회원) 토큰 — 폴더 수정·삭제 API 를 부를 때 쓴다. */
    String operatorToken;

    String operatorToken() throws Exception {
        if (operatorToken == null) {
            operatorToken = login("league-operator-" + UUID.randomUUID());
        }
        return operatorToken;
    }

    /** 운영 폴더(quizCount 문항)를 가진 리그를 저장소로 직접 시드 — 날짜를 자유롭게 두기 위해 Admin API 를 거치지 않는다. */
    League seedLeague(int quizCount, LocalDate startDate, LocalDate endDate) throws Exception {
        QuizFolder folder = QuizFolderFixtures.newFolder(subjectOf(operatorToken()), "운영 폴더", quizCount);
        quizFolderRepository.save(folder);
        League league = League.reconstitute(UUID.randomUUID().toString(), "리그 " + UUID.randomUUID(), folder.getId(),
                "admin-fixture", LeagueJoinMode.PUBLIC, League.startOf(startDate), League.endOf(endDate), Instant.now());
        return leagueRepository.save(league);
    }

    League upcomingLeague() throws Exception {
        return seedLeague(QUIZ_COUNT, today().plusDays(1), today().plusDays(3));
    }

    League runningLeague() throws Exception {
        return seedLeague(QUIZ_COUNT, today(), today().plusDays(2));
    }

    League endedLeague() throws Exception {
        return seedLeague(QUIZ_COUNT, today().minusDays(3), today().minusDays(1));
    }

    ResultActions join(String token, String leagueId, String nickname) throws Exception {
        return mockMvc.perform(post("/api/leagues/" + leagueId + "/join")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"" + nickname + "\"}"));
    }

    String newMember() throws Exception {
        return login("league-" + UUID.randomUUID());
    }

    /** 진행 중 리그 + 참가자(시작 후 참가는 API 로 막혀 있어 저장소로 직접 넣는다). */
    League runningLeagueWithParticipant(String memberId, String nickname) throws Exception {
        League league = runningLeague();
        participantRepository.save(LeagueParticipant.join(league.getId(), memberId, nickname, Instant.now()));
        return league;
    }

    List<LeagueQuiz> folderQuizzes(League league) {
        return folderReader.find(league.getFolderId()).orElseThrow().activeQuizzes();
    }

    ResultActions remaining(String token, String leagueId) throws Exception {
        return mockMvc.perform(get("/api/leagues/" + leagueId + "/quizzes/remaining").header("Authorization", "Bearer " + token));
    }

    ResultActions answer(String token, String leagueId, String quizId, String body) throws Exception {
        return mockMvc.perform(post("/api/leagues/" + leagueId + "/quizzes/" + quizId + "/answer")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    ResultActions answer(String token, String leagueId, String quizId, String selectedChoice, long elapsedMs) throws Exception {
        String choice = selectedChoice == null ? "null" : "\"" + selectedChoice + "\"";
        return answer(token, leagueId, quizId, "{\"selectedChoice\":" + choice + ",\"elapsedMs\":" + elapsedMs + "}");
    }

    /** 남은 문제 맨 앞 {quizId, choices} + 테스트가 운영 폴더에서 직접 찾은 정답("answer") — 응답 자체에는 정답이 없다. */
    Map<String, Object> firstRemaining(String token, String leagueId) throws Exception {
        String response = remaining(token, leagueId).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Map<String, Object> quiz = new java.util.HashMap<>(JsonPath.read(response, "$.quizzes[0]"));
        String folderId = leagueRepository.findById(leagueId).orElseThrow().getFolderId();
        String answer = folderReader.find(folderId).orElseThrow().activeQuizzes().stream()
                .filter(q -> q.quizId().equals(quiz.get("quizId"))).findFirst().orElseThrow().answer();
        quiz.put("answer", answer);
        return quiz;
    }

    ResultActions leave(String token, String leagueId) throws Exception {
        return mockMvc.perform(post("/api/leagues/" + leagueId + "/leave").header("Authorization", "Bearer " + token));
    }

    /** 참가자가 남은 문제 맨 앞 문항을 correct 여부대로 elapsedMs 에 푼다. */
    void solveLeagueQuiz(String token, String leagueId, boolean correct, long elapsedMs) throws Exception {
        Map<String, Object> quiz = firstRemaining(token, leagueId);
        @SuppressWarnings("unchecked")
        List<String> choices = (List<String>) quiz.get("choices");
        String pick = correct ? (String) quiz.get("answer")
                : choices.stream().filter(c -> !c.equals(quiz.get("answer"))).findFirst().orElseThrow();
        answer(token, leagueId, (String) quiz.get("quizId"), pick, elapsedMs).andExpect(status().isOk());
    }

    @Nested
    class 남은_문제 {
        @Test
        void 참가자는_안_푼_폴더_문항_전부를_폴더_순서로_받고_answer_는_없다() throws Exception {
            // given
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "나");
            List<String> expected = folderQuizzes(league).stream().map(LeagueQuiz::quizId).toList();

            // when
            String response = remaining(token, league.getId())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.leagueId").value(league.getId()))
                    .andExpect(jsonPath("$.leagueTitle").value(league.getTitle()))
                    .andExpect(jsonPath("$.totalQuizzes").value(QUIZ_COUNT))
                    .andExpect(jsonPath("$.solvedCount").value(0))
                    .andExpect(jsonPath("$.correctCount").value(0))
                    .andExpect(jsonPath("$.totalElapsedMs").value(0))
                    .andExpect(jsonPath("$.dailyQuota").doesNotExist())
                    .andExpect(jsonPath("$.quizzes[0].question").exists())
                    .andExpect(jsonPath("$.quizzes[0].answer").doesNotExist()) // 정답은 채점 응답에서만
                    .andExpect(jsonPath("$.quizzes[0].choices.length()").value(4))
                    .andExpect(jsonPath("$.quizzes[0].sourceName").value("자료.pdf"))
                    .andExpect(jsonPath("$.quizzes[0].sourceType").value("FILE"))
                    .andReturn().getResponse().getContentAsString();

            // then — 폴더 순서 그대로
            List<String> ids = JsonPath.read(response, "$.quizzes[*].quizId");
            assertThat(ids).hasSize(QUIZ_COUNT).isEqualTo(expected);
        }

        @Test
        void 푼_문항은_빠지고_진행_수치가_오른다() throws Exception {
            // given
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "나");
            List<String> order = folderQuizzes(league).stream().map(LeagueQuiz::quizId).toList();
            solveLeagueQuiz(token, league.getId(), true, 3_000);

            // when & then
            remaining(token, league.getId())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(QUIZ_COUNT - 1))
                    .andExpect(jsonPath("$.quizzes[0].quizId").value(order.get(1)))
                    .andExpect(jsonPath("$.solvedCount").value(1))
                    .andExpect(jsonPath("$.correctCount").value(1))
                    .andExpect(jsonPath("$.totalElapsedMs").value(3_000));
        }

        @Test
        void 미참가자는_403_LEAGUE_NOT_PARTICIPANT() throws Exception {
            // given
            League league = runningLeagueWithParticipant(subjectOf(newMember()), "남");

            // when & then
            remaining(newMember(), league.getId())
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_PARTICIPANT"));
        }

        @Test
        void 시작_전_리그는_빈_목록_200() throws Exception {
            // given
            String token = newMember();
            League league = upcomingLeague();
            join(token, league.getId(), "나").andExpect(status().isCreated());

            // when & then
            remaining(token, league.getId())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(0))
                    .andExpect(jsonPath("$.totalQuizzes").value(QUIZ_COUNT))
                    .andExpect(jsonPath("$.solvedCount").value(0));
        }

        @Test
        void 종료_리그도_빈_목록이지만_진행_수치는_남는다() throws Exception {
            // given
            String token = newMember();
            String me = subjectOf(token);
            League league = endedLeague();
            participantRepository.save(LeagueParticipant.join(league.getId(), me, "나", Instant.now()));
            attemptRepository.insert(LeagueAttempt.record(league.getId(), me, folderQuizzes(league).get(0).quizId(),
                    "x", true, 7_000L, Instant.now()));

            // when & then
            remaining(token, league.getId())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(0))
                    .andExpect(jsonPath("$.solvedCount").value(1))
                    .andExpect(jsonPath("$.correctCount").value(1))
                    .andExpect(jsonPath("$.totalElapsedMs").value(7_000));
        }

        @Test
        void 삭제된_퀴즈는_남은_문제와_전체_문제_수에서_빠진다() throws Exception {
            // given — 운영진이 1문항 삭제
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "나");
            String removed = folderQuizzes(league).get(0).quizId();
            mockMvc.perform(delete("/api/quiz-folders/" + league.getFolderId() + "/quizzes/" + removed)
                            .header("Authorization", "Bearer " + operatorToken()))
                    .andExpect(status().isNoContent());

            // when
            String response = remaining(token, league.getId()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalQuizzes").value(QUIZ_COUNT - 1))
                    .andReturn().getResponse().getContentAsString();

            // then
            List<String> ids = JsonPath.read(response, "$.quizzes[*].quizId");
            assertThat(ids).hasSize(QUIZ_COUNT - 1).doesNotContain(removed);
        }

        @Test
        void 없는_리그는_404() throws Exception {
            // when & then
            remaining(newMember(), "ghost").andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_FOUND"));
        }
    }

    @Nested
    class 채점 {
        @Test
        void 정답이면_correct_true_와_정답_누적_진행_수치() throws Exception {
            // given
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "나");
            Map<String, Object> quiz = firstRemaining(token, league.getId());

            // when & then
            answer(token, league.getId(), (String) quiz.get("quizId"), (String) quiz.get("answer"), 4_200)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.correct").value(true))
                    .andExpect(jsonPath("$.answer").value(quiz.get("answer")))
                    .andExpect(jsonPath("$.solvedCount").value(1))
                    .andExpect(jsonPath("$.correctCount").value(1))
                    .andExpect(jsonPath("$.totalElapsedMs").value(4_200));
        }

        @Test
        void 오답_보기와_null_은_correct_false_이고_시간은_누적된다() throws Exception {
            // given
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "나");
            Map<String, Object> first = firstRemaining(token, league.getId());
            @SuppressWarnings("unchecked")
            List<String> choices = (List<String>) first.get("choices");
            String wrong = choices.stream().filter(c -> !c.equals(first.get("answer"))).findFirst().orElseThrow();

            // when & then
            answer(token, league.getId(), (String) first.get("quizId"), wrong, 1_000)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.correct").value(false))
                    .andExpect(jsonPath("$.answer").value(first.get("answer")))
                    .andExpect(jsonPath("$.solvedCount").value(1))
                    .andExpect(jsonPath("$.correctCount").value(0));
            Map<String, Object> second = firstRemaining(token, league.getId());
            answer(token, league.getId(), (String) second.get("quizId"), null, 2_000)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.correct").value(false))
                    .andExpect(jsonPath("$.solvedCount").value(2))
                    .andExpect(jsonPath("$.correctCount").value(0))
                    .andExpect(jsonPath("$.totalElapsedMs").value(3_000));
        }

        @Test
        void 제한_시간_10초를_넘기면_정답_보기여도_오답이고_10_000_으로_저장한다() throws Exception {
            // given
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "나");
            Map<String, Object> quiz = firstRemaining(token, league.getId());

            // when & then
            answer(token, league.getId(), (String) quiz.get("quizId"), (String) quiz.get("answer"), 10_001)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.correct").value(false))
                    .andExpect(jsonPath("$.answer").value(quiz.get("answer")))
                    .andExpect(jsonPath("$.correctCount").value(0))
                    .andExpect(jsonPath("$.totalElapsedMs").value(LeagueAttempt.LEAGUE_TIME_LIMIT_MS));
            remaining(token, league.getId()).andExpect(jsonPath("$.totalElapsedMs").value(10_000));
        }

        @Test
        void 시간_초과로_보낸_null_보기는_오답으로_기록된다() throws Exception {
            // given
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "나");
            Map<String, Object> quiz = firstRemaining(token, league.getId());

            // when & then
            answer(token, league.getId(), (String) quiz.get("quizId"), null, 10_000)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.correct").value(false))
                    .andExpect(jsonPath("$.solvedCount").value(1))
                    .andExpect(jsonPath("$.totalElapsedMs").value(10_000));
        }

        @Test
        void elapsedMs_가_없거나_음수면_400_LEAGUE_INVALID_ELAPSED_이고_기록되지_않는다() throws Exception {
            // given
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "나");
            Map<String, Object> quiz = firstRemaining(token, league.getId());
            String quizId = (String) quiz.get("quizId");

            // when & then
            answer(token, league.getId(), quizId, "{\"selectedChoice\":\"x\"}")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("LEAGUE_INVALID_ELAPSED"));
            answer(token, league.getId(), quizId, "x", -1)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("LEAGUE_INVALID_ELAPSED"));
            remaining(token, league.getId())
                    .andExpect(jsonPath("$.solvedCount").value(0))
                    .andExpect(jsonPath("$.quizzes.length()").value(QUIZ_COUNT));
        }

        @Test
        void 같은_문항_두_번은_409_LEAGUE_QUIZ_ALREADY_ANSWERED() throws Exception {
            // given
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "나");
            Map<String, Object> quiz = firstRemaining(token, league.getId());
            answer(token, league.getId(), (String) quiz.get("quizId"), (String) quiz.get("answer"), 100).andExpect(status().isOk());

            // when & then
            answer(token, league.getId(), (String) quiz.get("quizId"), (String) quiz.get("answer"), 100)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_QUIZ_ALREADY_ANSWERED"));
        }

        @Test
        void 폴더에_없는_문항은_404_LEAGUE_QUIZ_NOT_IN_LEAGUE() throws Exception {
            // given — 없는 id, 다른 리그 폴더의 문항
            String token = newMember();
            String me = subjectOf(token);
            League league = runningLeagueWithParticipant(me, "나");
            League other = runningLeague();
            String foreign = folderQuizzes(other).get(0).quizId();

            // when & then
            answer(token, league.getId(), "ghost-quiz", "a", 100)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("LEAGUE_QUIZ_NOT_IN_LEAGUE"));
            answer(token, league.getId(), foreign, "a", 100)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("LEAGUE_QUIZ_NOT_IN_LEAGUE"));
        }

        @Test
        void 미참가자_403() throws Exception {
            // given
            League league = runningLeagueWithParticipant(subjectOf(newMember()), "남");

            // when & then
            answer(newMember(), league.getId(), "any", "a", 100)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_PARTICIPANT"));
        }

        @Test
        void 종료_또는_시작_전_리그는_409_LEAGUE_NOT_RUNNING() throws Exception {
            // given — 종료 리그에 참가자 직접 시드, 시작 전 리그는 API 로 참가
            String token = newMember();
            String me = subjectOf(token);
            League ended = endedLeague();
            participantRepository.save(LeagueParticipant.join(ended.getId(), me, "나", Instant.now()));
            League upcoming = upcomingLeague();
            join(token, upcoming.getId(), "나").andExpect(status().isCreated());

            // when & then
            answer(token, ended.getId(), folderQuizzes(ended).get(0).quizId(), "a", 100)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_RUNNING"));
            answer(token, upcoming.getId(), folderQuizzes(upcoming).get(0).quizId(), "a", 100)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_RUNNING"));
        }

        @Test
        void 리그_채점은_review_log_와_review_card_를_만들지_않는다() throws Exception {
            // given
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "나");
            Map<String, Object> quiz = firstRemaining(token, league.getId());
            Long logsBefore = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM review_log", Long.class);
            Long cardsBefore = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM review_card", Long.class);

            // when
            answer(token, league.getId(), (String) quiz.get("quizId"), (String) quiz.get("answer"), 100).andExpect(status().isOk());

            // then
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM review_log", Long.class)).isEqualTo(logsBefore);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM review_card", Long.class)).isEqualTo(cardsBefore);
        }

        @Test
        void attempt_로_리그_문항을_보내면_403_그대로() throws Exception {
            // given — 리그 문항은 운영 계정 소유라 기존 소유자 검사에 걸린다
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "나");
            Map<String, Object> quiz = firstRemaining(token, league.getId());

            // when & then
            mockMvc.perform(post("/api/reviews/cards/" + quiz.get("quizId") + "/attempt")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"grade\":\"GOOD\",\"selectedChoice\":\"" + quiz.get("answer") + "\",\"source\":\"APP\"}"))
                    .andExpect(status().isForbidden());
        }
    }

    ResultActions ranking(String token, String leagueId) throws Exception {
        return mockMvc.perform(get("/api/leagues/" + leagueId + "/ranking").header("Authorization", "Bearer " + token));
    }

    @Nested
    class 순위 {
        @Test
        void 정답률_내림차순이고_분모는_전체_문제_수_실시간이다() throws Exception {
            // given — A: 정답 2(1초씩), B: 정답 1·오답 1(0.5초씩). 전체 10문제 → 0.2 vs 0.1
            String a = newMember();
            String b = newMember();
            League league = runningLeagueWithParticipant(subjectOf(a), "에이");
            participantRepository.save(LeagueParticipant.join(league.getId(), subjectOf(b), "비", Instant.now().plusSeconds(1)));
            solveLeagueQuiz(a, league.getId(), true, 1_000);
            solveLeagueQuiz(a, league.getId(), true, 1_000);
            solveLeagueQuiz(b, league.getId(), true, 500);
            solveLeagueQuiz(b, league.getId(), false, 500);

            // when & then
            ranking(b, league.getId())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("RUNNING"))
                    .andExpect(jsonPath("$.totalQuizzes").value(QUIZ_COUNT))
                    .andExpect(jsonPath("$.participantCount").value(2))
                    .andExpect(jsonPath("$.winner").value((Object) null))
                    .andExpect(jsonPath("$.entries.length()").value(2))
                    .andExpect(jsonPath("$.entries[0].rank").value(1))
                    .andExpect(jsonPath("$.entries[0].nickname").value("에이"))
                    .andExpect(jsonPath("$.entries[0].accuracy").value(0.2))
                    .andExpect(jsonPath("$.entries[0].correct").value(2))
                    .andExpect(jsonPath("$.entries[0].solved").value(2))
                    .andExpect(jsonPath("$.entries[0].total").value(QUIZ_COUNT))
                    .andExpect(jsonPath("$.entries[0].totalElapsedMs").value(2_000))
                    .andExpect(jsonPath("$.entries[0].me").value(false))
                    .andExpect(jsonPath("$.entries[0].assigned").doesNotExist())
                    .andExpect(jsonPath("$.entries[1].nickname").value("비"))
                    .andExpect(jsonPath("$.entries[1].accuracy").value(0.1))
                    .andExpect(jsonPath("$.entries[1].solved").value(2))
                    .andExpect(jsonPath("$.entries[1].totalElapsedMs").value(1_000))
                    .andExpect(jsonPath("$.entries[1].me").value(true))
                    .andExpect(jsonPath("$.me.rank").value(2))
                    .andExpect(jsonPath("$.me.nickname").value("비"))
                    .andExpect(jsonPath("$.me.me").value(true));
        }

        @Test
        void 정답률_같으면_총_시간_빠른_쪽이_위() throws Exception {
            // given — A 1정답 5초(먼저 참가), B 1정답 1초
            String a = newMember();
            String b = newMember();
            League league = runningLeagueWithParticipant(subjectOf(a), "에이");
            participantRepository.save(LeagueParticipant.join(league.getId(), subjectOf(b), "비", Instant.now().plusSeconds(1)));
            solveLeagueQuiz(a, league.getId(), true, 5_000);
            solveLeagueQuiz(b, league.getId(), true, 1_000);

            // when & then
            ranking(a, league.getId())
                    .andExpect(jsonPath("$.entries[0].nickname").value("비"))
                    .andExpect(jsonPath("$.entries[0].totalElapsedMs").value(1_000))
                    .andExpect(jsonPath("$.entries[1].nickname").value("에이"))
                    .andExpect(jsonPath("$.me.rank").value(2));
        }

        @Test
        void 정답률_시간_같으면_먼저_참가한_쪽이_위() throws Exception {
            // given
            String a = newMember();
            String b = newMember();
            League league = runningLeagueWithParticipant(subjectOf(a), "에이");
            participantRepository.save(LeagueParticipant.join(league.getId(), subjectOf(b), "비", Instant.now().plusSeconds(5)));
            solveLeagueQuiz(b, league.getId(), true, 1_000);
            solveLeagueQuiz(a, league.getId(), true, 1_000);

            // when & then
            ranking(a, league.getId())
                    .andExpect(jsonPath("$.entries[0].nickname").value("에이"))
                    .andExpect(jsonPath("$.entries[1].nickname").value("비"));
        }

        @Test
        void 종료된_리그는_우승자를_준다() throws Exception {
            // given — 종료 리그: A 정답 1, B 기록 없음
            String a = newMember();
            String b = newMember();
            League league = endedLeague();
            String idA = subjectOf(a);
            participantRepository.save(LeagueParticipant.join(league.getId(), idA, "에이", Instant.now()));
            participantRepository.save(LeagueParticipant.join(league.getId(), subjectOf(b), "비", Instant.now().plusSeconds(1)));
            attemptRepository.insert(LeagueAttempt.record(league.getId(), idA, folderQuizzes(league).get(0).quizId(),
                    "x", true, 1_000L, Instant.now()));

            // when & then
            ranking(a, league.getId())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("ENDED"))
                    .andExpect(jsonPath("$.winner.nickname").value("에이"))
                    .andExpect(jsonPath("$.winner.accuracy").value(0.1))
                    .andExpect(jsonPath("$.winner.me").value(true))
                    .andExpect(jsonPath("$.entries[1].nickname").value("비"))
                    .andExpect(jsonPath("$.entries[1].accuracy").value(0.0))
                    .andExpect(jsonPath("$.entries[1].solved").value(0));
        }

        @Test
        void 비참가자도_조회할_수_있고_me_는_null() throws Exception {
            // given
            League league = runningLeagueWithParticipant(subjectOf(newMember()), "남");

            // when & then
            ranking(newMember(), league.getId())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.me").value((Object) null))
                    .andExpect(jsonPath("$.participantCount").value(1))
                    .andExpect(jsonPath("$.entries.length()").value(1))
                    .andExpect(jsonPath("$.entries[0].accuracy").value(0.0))
                    .andExpect(jsonPath("$.entries[0].solved").value(0))
                    .andExpect(jsonPath("$.entries[0].total").value(QUIZ_COUNT));
        }

        @Test
        void 없는_리그_순위는_404() throws Exception {
            // when & then
            ranking(newMember(), "ghost").andExpect(status().isNotFound());
        }
    }

    @Nested
    class 참가 {
        @Test
        void 시작_전_리그에_참가하면_201과_닉네임() throws Exception {
            // given
            String token = newMember();
            League league = upcomingLeague();

            // when & then
            join(token, league.getId(), "  문득이  ")
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.leagueId").value(league.getId()))
                    .andExpect(jsonPath("$.nickname").value("문득이"));
        }

        @Test
        void 이미_시작한_리그는_409_LEAGUE_ALREADY_STARTED() throws Exception {
            // given
            String token = newMember();
            League league = runningLeague();

            // when & then
            join(token, league.getId(), "늦참")
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_ALREADY_STARTED"));
        }

        @Test
        void 종료된_리그도_409_LEAGUE_ALREADY_STARTED() throws Exception {
            // given
            String token = newMember();
            League league = endedLeague();

            // when & then
            join(token, league.getId(), "늦참")
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_ALREADY_STARTED"));
        }

        @Test
        void 두_번_참가는_409_LEAGUE_ALREADY_JOINED() throws Exception {
            // given
            String token = newMember();
            League league = upcomingLeague();
            join(token, league.getId(), "하나").andExpect(status().isCreated());

            // when & then
            join(token, league.getId(), "둘")
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_ALREADY_JOINED"));
        }

        @Test
        void 대소문자만_다른_닉네임도_409_LEAGUE_NICKNAME_TAKEN() throws Exception {
            // given — collation(utf8mb4_0900_ai_ci)이 Kim 과 kim 을 같게 본다
            League league = upcomingLeague();
            join(newMember(), league.getId(), "Kim").andExpect(status().isCreated());

            // when & then
            join(newMember(), league.getId(), "kim")
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NICKNAME_TAKEN"));
        }

        @Test
        void 공백만_닉네임은_400_LEAGUE_INVALID_NICKNAME() throws Exception {
            // given
            League league = upcomingLeague();

            // when & then
            join(newMember(), league.getId(), "   ")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("LEAGUE_INVALID_NICKNAME"));
        }

        @Test
        void 없는_리그_404() throws Exception {
            // when & then
            join(newMember(), "ghost-league", "닉")
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_FOUND"));
        }
    }

    @Nested
    class 목록_상세 {
        @Test
        void 목록은_종료_전_리그만_시작순이고_내_참가_여부_닉네임_joinable_전체_문제_수를_싣는다() throws Exception {
            // given — upcoming(참가함)·upcoming(미참가)·running·ended
            String token = newMember();
            League joined = seedLeague(QUIZ_COUNT, today().plusDays(2), today().plusDays(2));
            League open = seedLeague(QUIZ_COUNT, today().plusDays(1), today().plusDays(1));
            League running = runningLeague();
            League ended = endedLeague();
            join(token, joined.getId(), "나").andExpect(status().isCreated());

            // when
            String response = mockMvc.perform(get("/api/leagues").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            // then
            List<Map<String, Object>> leagues = JsonPath.read(response, "$.leagues[*]");
            Map<String, Map<String, Object>> byId = new java.util.HashMap<>();
            leagues.forEach(l -> byId.put((String) l.get("leagueId"), l));
            assertThat(byId).containsKeys(joined.getId(), open.getId(), running.getId()).doesNotContainKey(ended.getId());
            List<String> ids = leagues.stream().map(l -> (String) l.get("leagueId")).toList();
            assertThat(ids.indexOf(running.getId())).isLessThan(ids.indexOf(open.getId()));
            assertThat(ids.indexOf(open.getId())).isLessThan(ids.indexOf(joined.getId()));
            assertThat(byId.get(joined.getId())).containsEntry("status", "UPCOMING").containsEntry("joined", true)
                    .containsEntry("joinable", false).containsEntry("myNickname", "나").containsEntry("participantCount", 1)
                    .containsEntry("totalQuizzes", QUIZ_COUNT).doesNotContainKeys("dailyQuota", "answeredToday", "averageAccuracy");
            assertThat(byId.get(open.getId())).containsEntry("joined", false).containsEntry("joinable", true)
                    .containsEntry("participantCount", 0);
            assertThat(byId.get(running.getId())).containsEntry("status", "RUNNING").containsEntry("joinable", false);
            assertThat(byId.get(open.getId()).get("myNickname")).isNull();
        }

        @Test
        void 상세는_폴더명과_참가자_수를_싣고_미참가면_myRank_와_내_값이_null() throws Exception {
            // given
            String token = newMember();
            League league = upcomingLeague();
            join(newMember(), league.getId(), "남").andExpect(status().isCreated());

            // when & then
            mockMvc.perform(get("/api/leagues/" + league.getId()).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.leagueId").value(league.getId()))
                    .andExpect(jsonPath("$.title").value(league.getTitle()))
                    .andExpect(jsonPath("$.status").value("UPCOMING"))
                    .andExpect(jsonPath("$.folderName").value("운영 폴더"))
                    .andExpect(jsonPath("$.totalQuizzes").value(QUIZ_COUNT))
                    .andExpect(jsonPath("$.participantCount").value(1))
                    .andExpect(jsonPath("$.joined").value(false))
                    .andExpect(jsonPath("$.joinable").value(true))
                    .andExpect(jsonPath("$.solvedCount").value(0))
                    .andExpect(jsonPath("$.correctCount").value(0))
                    .andExpect(jsonPath("$.totalElapsedMs").value(0))
                    .andExpect(jsonPath("$.myAccuracy").value((Object) null))
                    .andExpect(jsonPath("$.myTopPercent").value((Object) null))
                    .andExpect(jsonPath("$.myRank").value((Object) null))
                    .andExpect(jsonPath("$.winner").value((Object) null));
        }

        @Test
        void 목록_항목은_내_위치를_싣는다_푼_수_맞힌_수_총_시간_정답률_상위_퍼센트() throws Exception {
            // given — 진행 중 리그: 나(정답 2, 3초+2초), B(정답 1·오답 1)
            String token = newMember();
            String me = subjectOf(token);
            League league = runningLeagueWithParticipant(me, "나");
            String b = newMember();
            participantRepository.save(LeagueParticipant.join(league.getId(), subjectOf(b), "비", Instant.now().plusSeconds(1)));
            solveLeagueQuiz(token, league.getId(), true, 3_000);
            solveLeagueQuiz(token, league.getId(), true, 2_000);
            solveLeagueQuiz(b, league.getId(), true, 1_000);
            solveLeagueQuiz(b, league.getId(), false, 1_000);
            League upcoming = upcomingLeague();
            join(token, upcoming.getId(), "나").andExpect(status().isCreated());

            // when
            String response = mockMvc.perform(get("/api/leagues").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            // then — 진행 중·참가: 푼 2·맞힌 2·5초·정답률 2/10·2명 중 1위 → 상위 50%
            List<Map<String, Object>> leagues = JsonPath.read(response, "$.leagues[*]");
            Map<String, Map<String, Object>> byId = new java.util.HashMap<>();
            leagues.forEach(l -> byId.put((String) l.get("leagueId"), l));
            Map<String, Object> mine = byId.get(league.getId());
            assertThat(mine).containsEntry("totalQuizzes", QUIZ_COUNT).containsEntry("solvedCount", 2)
                    .containsEntry("correctCount", 2).containsEntry("totalElapsedMs", 5_000)
                    .containsEntry("myAccuracy", 0.2).containsEntry("myTopPercent", 50);
            // 시작 전·참가: 기록 없음 — 0 / 정답률 0.0 / 혼자라 상위 % null
            Map<String, Object> soon = byId.get(upcoming.getId());
            assertThat(soon).containsEntry("solvedCount", 0).containsEntry("correctCount", 0).containsEntry("totalElapsedMs", 0)
                    .containsEntry("myAccuracy", 0.0);
            assertThat(soon.get("myTopPercent")).isNull();
            // 미참가자: 0, 내 값 null
            String otherResponse = mockMvc.perform(get("/api/leagues").header("Authorization", "Bearer " + newMember()))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            List<Map<String, Object>> otherLeagues = JsonPath.read(otherResponse, "$.leagues[*]");
            Map<String, Object> notJoined = otherLeagues.stream().filter(l -> league.getId().equals(l.get("leagueId"))).findFirst().orElseThrow();
            assertThat(notJoined).containsEntry("solvedCount", 0).containsEntry("joined", false);
            assertThat(notJoined.get("myAccuracy")).isNull();
            assertThat(notJoined.get("myTopPercent")).isNull();

            // 상세도 같은 값 — myAccuracy 는 myRank.accuracy 와 같다
            mockMvc.perform(get("/api/leagues/" + league.getId()).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.solvedCount").value(2))
                    .andExpect(jsonPath("$.correctCount").value(2))
                    .andExpect(jsonPath("$.totalElapsedMs").value(5_000))
                    .andExpect(jsonPath("$.myAccuracy").value(0.2))
                    .andExpect(jsonPath("$.myTopPercent").value(50))
                    .andExpect(jsonPath("$.myRank.rank").value(1))
                    .andExpect(jsonPath("$.myRank.accuracy").value(0.2))
                    .andExpect(jsonPath("$.myRank.solved").value(2))
                    .andExpect(jsonPath("$.myRank.total").value(QUIZ_COUNT))
                    .andExpect(jsonPath("$.myRank.totalElapsedMs").value(5_000))
                    .andExpect(jsonPath("$.myRank.me").value(true))
                    .andExpect(jsonPath("$.winner").value((Object) null));
        }

        @Test
        void 참가자가_나_혼자면_상위_퍼센트는_null() throws Exception {
            // given
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "나");
            solveLeagueQuiz(token, league.getId(), true, 1_000);

            // when & then
            mockMvc.perform(get("/api/leagues/" + league.getId()).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.myAccuracy").value(0.1))
                    .andExpect(jsonPath("$.myTopPercent").value((Object) null))
                    .andExpect(jsonPath("$.solvedCount").value(1));
        }

        @Test
        void 목록과_상세는_순위_위에서부터_참가자_닉네임_3개까지_싣는다() throws Exception {
            // given — 4명 참가: 다(정답 2) > 가(정답 1, 1초) > 나(정답 1, 2초) > 라(0)
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "가");
            String b = newMember();
            String c = newMember();
            String d = newMember();
            participantRepository.save(LeagueParticipant.join(league.getId(), subjectOf(b), "나", Instant.now().plusSeconds(1)));
            participantRepository.save(LeagueParticipant.join(league.getId(), subjectOf(c), "다", Instant.now().plusSeconds(2)));
            participantRepository.save(LeagueParticipant.join(league.getId(), subjectOf(d), "라", Instant.now().plusSeconds(3)));
            solveLeagueQuiz(c, league.getId(), true, 1_000);
            solveLeagueQuiz(c, league.getId(), true, 1_000);
            solveLeagueQuiz(token, league.getId(), true, 1_000);
            solveLeagueQuiz(b, league.getId(), true, 2_000);

            // when
            String response = mockMvc.perform(get("/api/leagues").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            // then
            List<String> preview = JsonPath.read(response, "$.leagues[?(@.leagueId == '" + league.getId() + "')].previewNicknames[*]");
            assertThat(preview).containsExactly("다", "가", "나");
            mockMvc.perform(get("/api/leagues/" + league.getId()).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.previewNicknames.length()").value(3))
                    .andExpect(jsonPath("$.previewNicknames[0]").value("다"));
        }

        @Test
        void 참가자가_없으면_previewNicknames_는_빈_배열() throws Exception {
            // given
            League league = upcomingLeague();

            // when & then
            mockMvc.perform(get("/api/leagues/" + league.getId()).header("Authorization", "Bearer " + newMember()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.previewNicknames").isArray())
                    .andExpect(jsonPath("$.previewNicknames.length()").value(0));
        }

        @Test
        void 없는_리그_상세는_404() throws Exception {
            // when & then
            mockMvc.perform(get("/api/leagues/ghost").header("Authorization", "Bearer " + newMember()))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_FOUND"));
        }
    }

    @Nested
    class 나가기 {
        @Test
        void 시작_전_리그에서_나가면_204_이고_참가자에서_빠지며_같은_닉네임으로_다시_참가할_수_있다() throws Exception {
            // given
            String token = newMember();
            League league = upcomingLeague();
            join(token, league.getId(), "나갈사람").andExpect(status().isCreated());

            // when
            leave(token, league.getId()).andExpect(status().isNoContent());

            // then
            assertThat(participantRepository.find(league.getId(), subjectOf(token))).isEmpty();
            ranking(token, league.getId()).andExpect(jsonPath("$.participantCount").value(0));
            join(token, league.getId(), "나갈사람").andExpect(status().isCreated());
        }

        @Test
        void 진행_중이어도_한_문제도_안_풀었으면_나갈_수_있다() throws Exception {
            // given
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "안푼사람");

            // when
            leave(token, league.getId()).andExpect(status().isNoContent());

            // then
            assertThat(participantRepository.find(league.getId(), subjectOf(token))).isEmpty();
        }

        @Test
        void 한_문제라도_풀었으면_409_LEAGUE_ALREADY_SOLVED_이고_참가자로_남는다() throws Exception {
            // given
            String token = newMember();
            League league = runningLeagueWithParticipant(subjectOf(token), "푼사람");
            solveLeagueQuiz(token, league.getId(), false, 1_000L);

            // when & then
            leave(token, league.getId())
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_ALREADY_SOLVED"));
            assertThat(participantRepository.find(league.getId(), subjectOf(token))).isPresent();
        }

        @Test
        void 종료된_리그는_409_LEAGUE_ALREADY_ENDED() throws Exception {
            // given
            String token = newMember();
            League league = endedLeague();
            participantRepository.save(LeagueParticipant.join(league.getId(), subjectOf(token), "끝난사람", Instant.now()));

            // when & then
            leave(token, league.getId())
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_ALREADY_ENDED"));
            assertThat(participantRepository.find(league.getId(), subjectOf(token))).isPresent();
        }

        @Test
        void 참가자가_아니면_403_LEAGUE_NOT_PARTICIPANT() throws Exception {
            // given
            League league = upcomingLeague();

            // when & then
            leave(newMember(), league.getId())
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_PARTICIPANT"));
        }

        @Test
        void 없는_리그는_404_LEAGUE_NOT_FOUND() throws Exception {
            // when & then
            leave(newMember(), "no-such-league")
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_FOUND"));
        }
    }
}
