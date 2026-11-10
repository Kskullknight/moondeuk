package kr.moondeuk.api.league.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import kr.moondeuk.api.league.domain.League;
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

// Admin 리그 API(리그 v2): 개설(기간·폴더 최소 문항 수 검증)·목록·삭제. allowlist(app.admin.member-ids=admin-fixture) 인가. dailyQuota·수동 배정 없음.
class AdminLeagueApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    QuizFolderRepository quizFolderRepository;
    @Autowired
    LeagueRepository leagueRepository;
    @Autowired
    JdbcTemplate jdbcTemplate;

    private String adminToken() {
        return tokenService.issueAccessToken("admin-fixture");
    }

    private String folderWith(int quizCount) {
        QuizFolder folder = QuizFolderFixtures.newFolder(UUID.randomUUID().toString(), "운영 폴더", quizCount);
        quizFolderRepository.save(folder);
        return folder.getId();
    }

    private static LocalDate today() {
        return LocalDate.now(League.KST);
    }

    private static LocalDate tomorrow() {
        return today().plusDays(1);
    }

    /** 진행 중 리그 — 개설 API 는 내일부터만 허용하므로 저장소로 직접 시드한다. */
    private String seedRunningLeague(String folderId) {
        League league = League.reconstitute(UUID.randomUUID().toString(), "진행 리그 " + UUID.randomUUID(), folderId,
                "admin-fixture", kr.moondeuk.api.league.domain.LeagueJoinMode.PUBLIC,
                League.startOf(today()), League.endOf(today().plusDays(1)), Instant.now());
        return leagueRepository.save(league).getId();
    }

    private static String body(String title, String folderId, LocalDate start, LocalDate end) {
        return "{\"title\":\"" + title + "\",\"folderId\":\"" + folderId + "\",\"startDate\":\"" + start
                + "\",\"endDate\":\"" + end + "\"}";
    }

    private String create(String token, String folderId, LocalDate start, LocalDate end) throws Exception {
        String response = mockMvc.perform(post("/api/admin/leagues")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("리그 " + UUID.randomUUID(), folderId, start, end)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.leagueId");
    }

    @Nested
    class 개설 {
        @Test
        void 관리자가_리그를_개설하면_201과_leagueId() throws Exception {
            // given — 최소 문항 수(10)만 채운 폴더, 내일부터 3일
            String folderId = folderWith(League.MIN_QUIZ_COUNT);

            // when
            String leagueId = create(adminToken(), folderId, tomorrow(), tomorrow().plusDays(2));

            // then
            League saved = leagueRepository.findById(leagueId).orElseThrow();
            assertThat(saved.getFolderId()).isEqualTo(folderId);
            assertThat(saved.getCreatorMemberId()).isEqualTo("admin-fixture");
            assertThat(saved.getStartsAt()).isEqualTo(League.startOf(tomorrow()));
            assertThat(saved.getEndsAt()).isEqualTo(League.endOf(tomorrow().plusDays(2)));
        }

        @Test
        void 문항이_부족하면_400_LEAGUE_FOLDER_TOO_SMALL_required_actual() throws Exception {
            // given — 9문항(최소 10). 기간과 무관
            String folderId = folderWith(9);

            // when & then
            mockMvc.perform(post("/api/admin/leagues")
                            .header("Authorization", "Bearer " + adminToken())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("리그", folderId, tomorrow(), tomorrow().plusDays(2))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("LEAGUE_FOLDER_TOO_SMALL"))
                    .andExpect(jsonPath("$.required").value(League.MIN_QUIZ_COUNT))
                    .andExpect(jsonPath("$.actual").value(9));
        }

        @Test
        void 종료일이_시작일보다_빠르면_400_LEAGUE_INVALID_PERIOD() throws Exception {
            // given
            String folderId = folderWith(League.MIN_QUIZ_COUNT);

            // when & then
            mockMvc.perform(post("/api/admin/leagues")
                            .header("Authorization", "Bearer " + adminToken())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("리그", folderId, today().plusDays(2), tomorrow())))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("LEAGUE_INVALID_PERIOD"));
        }

        @Test
        void 시작일이_오늘이면_400_LEAGUE_INVALID_PERIOD() throws Exception {
            // given — 오늘 00:00 은 지났으므로 개설 즉시 RUNNING(참가·삭제 불가 좀비)이 된다 → 내일부터만
            String folderId = folderWith(League.MIN_QUIZ_COUNT);

            // when & then
            mockMvc.perform(post("/api/admin/leagues")
                            .header("Authorization", "Bearer " + adminToken())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("리그", folderId, today(), today().plusDays(2))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("LEAGUE_INVALID_PERIOD"));
        }

        @Test
        void 시작일이_과거면_400() throws Exception {
            // given
            String folderId = folderWith(League.MIN_QUIZ_COUNT);

            // when & then
            mockMvc.perform(post("/api/admin/leagues")
                            .header("Authorization", "Bearer " + adminToken())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("리그", folderId, today().minusDays(1), today().plusDays(1))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("LEAGUE_INVALID_PERIOD"));
        }

        @Test
        void 없는_폴더면_404() throws Exception {
            // when & then
            mockMvc.perform(post("/api/admin/leagues")
                            .header("Authorization", "Bearer " + adminToken())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("리그", "ghost-folder", tomorrow(), tomorrow())))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 비관리자는_403이고_리그가_생기지_않는다() throws Exception {
            // given
            String outsider = login("league-admin-outsider-" + UUID.randomUUID());
            String folderId = folderWith(League.MIN_QUIZ_COUNT);
            Long before = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM league WHERE folder_id = ?", Long.class, folderId);

            // when & then
            mockMvc.perform(post("/api/admin/leagues")
                            .header("Authorization", "Bearer " + outsider)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("리그", folderId, tomorrow(), tomorrow())))
                    .andExpect(status().isForbidden());
            Long after = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM league WHERE folder_id = ?", Long.class, folderId);
            assertThat(after).isEqualTo(before).isZero();
        }
    }

    @Nested
    class 목록_삭제 {
        @Test
        void 목록은_종료_포함_최신순이고_참가자_수를_싣는다() throws Exception {
            // given
            String first = create(adminToken(), folderWith(10), tomorrow(), tomorrow());
            String second = create(adminToken(), folderWith(10), tomorrow(), tomorrow());

            // when
            String response = mockMvc.perform(get("/api/admin/leagues")
                            .header("Authorization", "Bearer " + adminToken()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.leagues[*].leagueId").value(hasItem(first)))
                    .andReturn().getResponse().getContentAsString();

            // then — 나중에 만든 것이 먼저
            java.util.List<String> ids = JsonPath.read(response, "$.leagues[*].leagueId");
            assertThat(ids.indexOf(second)).isLessThan(ids.indexOf(first));
            assertThat(JsonPath.<Integer>read(response, "$.leagues[" + ids.indexOf(first) + "].participantCount")).isZero();
            assertThat(JsonPath.<String>read(response, "$.leagues[" + ids.indexOf(first) + "].status")).isEqualTo("UPCOMING");
            assertThat(JsonPath.<java.util.Map<String, Object>>read(response, "$.leagues[" + ids.indexOf(first) + "]"))
                    .doesNotContainKey("dailyQuota");
        }

        @Test
        void 시작_전_리그만_삭제_204_시작_후_409_LEAGUE_ALREADY_STARTED() throws Exception {
            // given
            String upcoming = create(adminToken(), folderWith(10), tomorrow(), tomorrow());
            String running = seedRunningLeague(folderWith(10));

            // when & then
            mockMvc.perform(delete("/api/admin/leagues/" + upcoming)
                            .header("Authorization", "Bearer " + adminToken()))
                    .andExpect(status().isNoContent());
            assertThat(leagueRepository.findById(upcoming)).isEmpty();
            mockMvc.perform(delete("/api/admin/leagues/" + running)
                            .header("Authorization", "Bearer " + adminToken()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_ALREADY_STARTED"));
            assertThat(leagueRepository.findById(running)).isPresent();
        }

        @Test
        void 없는_리그_404_LEAGUE_NOT_FOUND() throws Exception {
            // when & then
            mockMvc.perform(delete("/api/admin/leagues/ghost")
                            .header("Authorization", "Bearer " + adminToken()))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_FOUND"));
        }
    }
}
