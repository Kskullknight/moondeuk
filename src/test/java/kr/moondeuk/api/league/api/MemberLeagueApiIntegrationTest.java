package kr.moondeuk.api.league.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.league.application.LeagueGenerationHook;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueLifecycle;
import kr.moondeuk.api.league.domain.LeagueParticipant;
import kr.moondeuk.api.league.domain.LeagueStatus;
import kr.moondeuk.api.league.repository.LeagueFolderReader;
import kr.moondeuk.api.league.repository.LeagueParticipantRepository;
import kr.moondeuk.api.league.repository.LeagueRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.FakeS3ContentWriter;
import kr.moondeuk.api.support.QuizFolderFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

// 사용자 리그(리그 v3): 개설 = 생성 시작(PREPARING → READY/CANCELED)·리그 문제집 숨김·취소·초대 코드·목록 노출 규칙.
// 테스트 컨텍스트는 비동기 실행기가 동기라 POST /api/leagues 가 돌아오면 생성 잡과 리그 반영까지 끝나 있다.
class MemberLeagueApiIntegrationTest extends AbstractApiIntegrationTest {

    static final int GENERATED = 3;

    @Autowired
    LeagueRepository leagueRepository;
    @Autowired
    LeagueParticipantRepository participantRepository;
    @Autowired
    LeagueFolderReader folderReader;
    @Autowired
    LeagueGenerationHook generationHook;
    @Autowired
    QuizFolderRepository quizFolderRepository;
    @Autowired
    ReviewCardService reviewCardService;
    @Autowired
    ContentRepository contentRepository;
    @Autowired
    FakeS3ContentWriter s3Writer;
    @Autowired
    JdbcTemplate jdbcTemplate;
    @Autowired
    @Qualifier("sdkBedrockLlmClient")
    LlmClient llmClient;

    @BeforeEach
    void fakeLlm() {
        FakeLlmClient fake = (FakeLlmClient) llmClient;
        fake.commands = java.util.stream.IntStream.range(0, GENERATED)
                .mapToObj(i -> new QuizCommand("질문" + i, "정답" + i, List.of("정답" + i, "오답A" + i, "오답B" + i, "오답C" + i)))
                .toList();
        fake.failNext = false;
        fake.error = null;
    }

    static LocalDate today() {
        return LocalDate.now(League.KST);
    }

    String newMember() throws Exception {
        return login("member-league-" + UUID.randomUUID());
    }

    String seedFile(String memberId) {
        byte[] bytes = "# 노트\n\n내용".getBytes(StandardCharsets.UTF_8);
        String url = s3Writer.upload("member/" + memberId + "/file/" + UUID.randomUUID() + ".md", bytes, "text/markdown");
        Content content = contentRepository.save(Content.create(UUID.randomUUID().toString(), memberId, "노트.md",
                FileType.MD, bytes.length, url));
        contentRepository.updateLlmInputTokens(content.getId(), 1_000);
        return content.getId();
    }

    /** 지금(분 단위 버림) + days 일. */
    static Instant inDays(int days) {
        return Instant.now().truncatedTo(ChronoUnit.MINUTES).plus(Duration.ofDays(days));
    }

    static String json(Object value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    String body(boolean startNow, Instant startsAt, Instant endsAt, String title, String joinMode, String nickname,
                String fileId) {
        return """
                {"title": %s, "startNow": %s, "startsAt": %s, "endsAt": %s, "joinMode": "%s", "nickname": %s,
                 "folder": {"fileIds": ["%s"]}}
                """.formatted(json(title), startNow, json(startsAt), json(endsAt), joinMode, json(nickname), fileId);
    }

    /** 예약 시작 개설 요청. */
    String body(String title, Instant start, Instant end, String joinMode, String nickname, String fileId) {
        return body(false, start, end, title, joinMode, nickname, fileId);
    }

    ResultActions create(String token, String body) throws Exception {
        return mockMvc.perform(post("/api/leagues").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** 내일 시작 3일짜리 예약 리그를 연다 → leagueId. */
    String createLeague(String token, String joinMode) throws Exception {
        String response = create(token, body("우리 리그", inDays(1), inDays(4), joinMode, "개설자",
                seedFile(subjectOf(token))))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.leagueId");
    }

    ResultActions detail(String token, String leagueId) throws Exception {
        return mockMvc.perform(get("/api/leagues/" + leagueId).header("Authorization", "Bearer " + token));
    }

    ResultActions join(String token, String leagueId, String nickname) throws Exception {
        return mockMvc.perform(post("/api/leagues/" + leagueId + "/join").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"" + nickname + "\"}"));
    }

    ResultActions joinByCode(String token, String code, String nickname) throws Exception {
        return mockMvc.perform(post("/api/leagues/invites/" + code + "/join").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"" + nickname + "\"}"));
    }

    List<String> listedIds(String token) throws Exception {
        String response = mockMvc.perform(get("/api/leagues").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.leagues[*].leagueId");
    }

    List<String> folderIdsInList(String token) throws Exception {
        String response = mockMvc.perform(get("/api/quiz-folders").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.folders[*].folderId");
    }

    int balance(String memberId) {
        return jdbcTemplate.queryForObject(
                "SELECT subscription_balance + balance FROM member_credit WHERE member_id = ?", Integer.class, memberId);
    }

    /** 저장소로 직접 시드한 사용자 리그(날짜 자유). folder 가 있으면 READY. */
    League seedMemberLeague(String creatorId, LeagueJoinMode mode, LocalDate start, LocalDate end,
                            LeagueLifecycle lifecycle, String folderId, String jobId) {
        String code = mode == LeagueJoinMode.CODE
                ? UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase() : null;
        League league = League.reconstitute(UUID.randomUUID().toString(), "시드 리그 " + UUID.randomUUID(), folderId,
                creatorId, mode, League.startOf(start), League.endOf(end), Instant.now(), lifecycle, jobId, code, false);
        leagueRepository.save(league);
        participantRepository.save(LeagueParticipant.join(league.getId(), creatorId, "개설자", Instant.now()));
        return league;
    }

    String seedFolder(String memberId) {
        QuizFolder folder = QuizFolderFixtures.newFolder(memberId, "시드 폴더", 3);
        quizFolderRepository.save(folder);
        return folder.getId();
    }

    /** 큐 경로의 생성 중 폴더(DEV-694) — 첫 묶음 3문항이 붙고 generating_job_id 가 남아 있는 상태. */
    String seedGeneratingFolder(String memberId, String jobId) {
        QuizFolder base = QuizFolderFixtures.newFolder(memberId, "만드는 중 폴더", 3);
        quizFolderRepository.save(QuizFolder.reconstitute(base.getId(), memberId, base.getSources(), base.getName(),
                true, false, base.getCreatedAt(), base.getUpdatedAt(), base.getQuizzes(), jobId));
        return base.getId();
    }

    /** 생성 잡 마무리가 하는 일 — 생성 중 표식을 푼다. */
    void finishGenerating(String folderId) {
        jdbcTemplate.update("UPDATE quiz_folder SET generating_job_id = NULL WHERE folder_id = ?", folderId);
    }

    @Nested
    class 개설 {
        @Test
        void 개설하면_생성이_끝나_READY_가_되고_개설자가_첫_참가자다() throws Exception {
            // given
            String token = newMember();

            // when
            Instant startsAt = inDays(1);
            String response = create(token, body("  우리 리그 ", startsAt, inDays(4), "PUBLIC", "개설자",
                    seedFile(subjectOf(token))))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.leagueId").isString())
                    .andExpect(jsonPath("$.jobId").isString())
                    .andExpect(jsonPath("$.inviteCode").isString())
                    .andReturn().getResponse().getContentAsString();
            String leagueId = JsonPath.read(response, "$.leagueId");
            String jobId = JsonPath.read(response, "$.jobId");
            String code = JsonPath.read(response, "$.inviteCode");

            // then
            League league = leagueRepository.findById(leagueId).orElseThrow();
            assertThat(league.getLifecycle()).isEqualTo(LeagueLifecycle.READY);
            assertThat(league.getGenerationJobId()).isEqualTo(jobId);
            assertThat(league.isOfficial()).isFalse();
            detail(token, leagueId)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.title").value("우리 리그"))
                    .andExpect(jsonPath("$.status").value("UPCOMING"))
                    .andExpect(jsonPath("$.startNow").value(false))
                    .andExpect(jsonPath("$.startsAt").value(startsAt.toString()))
                    .andExpect(jsonPath("$.totalQuizzes").value(GENERATED))
                    .andExpect(jsonPath("$.participantCount").value(1))
                    .andExpect(jsonPath("$.joined").value(true))
                    .andExpect(jsonPath("$.myNickname").value("개설자"))
                    .andExpect(jsonPath("$.official").value(false))
                    .andExpect(jsonPath("$.joinMode").value("PUBLIC"))
                    .andExpect(jsonPath("$.creatorNickname").value("개설자"))
                    .andExpect(jsonPath("$.isCreator").value(true))
                    .andExpect(jsonPath("$.inviteCode").value(code))
                    .andExpect(jsonPath("$.importable").value(false))
                    .andExpect(jsonPath("$.folderName").value("우리 리그"));
            // 생성 잡도 평소처럼 성공(폴더 id 는 리그 문제집)
            mockMvc.perform(get("/api/reviews/jobs/" + jobId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.folderId").value(league.getFolderId()));
        }

        @Test
        void 평소_생성과_같은_경로로_크레딧을_차감한다() throws Exception {
            // given
            String token = newMember();
            int before = balance(subjectOf(token));

            // when
            createLeague(token, "PUBLIC");

            // then — 시드 파일 1개 = 1크레딧
            assertThat(balance(subjectOf(token))).isEqualTo(before - 1);
        }

        @Test
        void 생성이_실패하면_CANCELED_이고_크레딧은_환불된다() throws Exception {
            // given
            String token = newMember();
            int before = balance(subjectOf(token));
            ((FakeLlmClient) llmClient).error = new RuntimeException("LLM 장애");

            // when
            String leagueId = createLeague(token, "PUBLIC");

            // then — 개설자에게만 CANCELED 로 보이고 목록에는 없다
            assertThat(leagueRepository.findById(leagueId).orElseThrow().statusAt(Instant.now()))
                    .isEqualTo(LeagueStatus.CANCELED);
            detail(token, leagueId).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));
            detail(newMember(), leagueId).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_FOUND"));
            assertThat(listedIds(token)).doesNotContain(leagueId);
            assertThat(balance(subjectOf(token))).isEqualTo(before);
        }

        @Test
        void CODE_리그는_초대_코드를_발급하고_개설자와_참가자에게만_보여준다() throws Exception {
            // given
            String token = newMember();

            // when
            String response = create(token, body("코드 리그", inDays(1), inDays(2), "CODE", "개설자",
                    seedFile(subjectOf(token))))
                    .andExpect(status().isAccepted())
                    .andReturn().getResponse().getContentAsString();
            String leagueId = JsonPath.read(response, "$.leagueId");
            String code = JsonPath.read(response, "$.inviteCode");

            // then
            assertThat(code).matches("[A-HJ-NP-Z2-9]{6}");
            detail(token, leagueId).andExpect(jsonPath("$.inviteCode").value(code))
                    .andExpect(jsonPath("$.joinMode").value("CODE"));
            detail(newMember(), leagueId).andExpect(jsonPath("$.inviteCode").doesNotExist())
                    .andExpect(jsonPath("$.isCreator").value(false));
            String friend = newMember();
            joinByCode(friend, code, "친구").andExpect(status().isCreated());
            detail(friend, leagueId).andExpect(jsonPath("$.inviteCode").value(code))
                    .andExpect(jsonPath("$.isCreator").value(false));
        }

        @Test
        void 제목_기간_닉네임_오류는_각각의_400_코드이고_리그도_잡도_없다() throws Exception {
            // given
            String token = newMember();
            String fileId = seedFile(subjectOf(token));
            int before = balance(subjectOf(token));

            // when & then
            create(token, body(" ", inDays(1), inDays(2), "PUBLIC", "나", fileId))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LEAGUE_INVALID_TITLE"));
            create(token, body("리그", inDays(0), inDays(1), "PUBLIC", "나", fileId))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LEAGUE_INVALID_PERIOD"));
            create(token, body("리그", inDays(31), inDays(32), "PUBLIC", "나", fileId))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LEAGUE_INVALID_PERIOD"));
            create(token, body("리그", inDays(1), inDays(16), "PUBLIC", "나", fileId)) // 15일
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LEAGUE_INVALID_PERIOD"));
            create(token, body("리그", inDays(1), inDays(1).plus(Duration.ofMinutes(59)), "PUBLIC", "나", fileId)) // 1시간 미만
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LEAGUE_INVALID_PERIOD"));
            create(token, body("리그", null, inDays(2), "PUBLIC", "나", fileId)) // 예약 시작인데 시작 없음
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LEAGUE_INVALID_PERIOD"));
            create(token, body(true, null, Instant.now().plus(Duration.ofMinutes(30)), "리그", "PUBLIC", "나", fileId))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LEAGUE_INVALID_PERIOD"));
            create(token, body(true, null, inDays(15), "리그", "PUBLIC", "나", fileId))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LEAGUE_INVALID_PERIOD"));
            create(token, body(true, null, null, "리그", "PUBLIC", "나", fileId))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LEAGUE_INVALID_PERIOD"));
            create(token, body("리그", inDays(1), inDays(2), "PUBLIC", "  ", fileId))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LEAGUE_INVALID_NICKNAME"));
            assertThat(balance(subjectOf(token))).isEqualTo(before);
            assertThat(leagueRepository.findOpenByCreator(subjectOf(token), Instant.now())).isEmpty();
        }

        @Test
        void 크레딧이_부족하면_생성_경로의_403_이고_리그는_없다() throws Exception {
            // given
            String token = newMember();
            jdbcTemplate.update("UPDATE member_credit SET subscription_balance = 0, balance = 0 WHERE member_id = ?",
                    subjectOf(token));

            // when & then
            create(token, body("리그", inDays(1), inDays(2), "PUBLIC", "나", seedFile(subjectOf(token))))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("INSUFFICIENT_CREDIT"));
            assertThat(leagueRepository.findOpenByCreator(subjectOf(token), Instant.now())).isEmpty();
        }

        @Test
        void 시작_전_진행_중_리그가_3개면_409_LEAGUE_CREATE_LIMIT() throws Exception {
            // given
            String token = newMember();
            createLeague(token, "PUBLIC");
            createLeague(token, "CODE");
            createLeague(token, "PUBLIC");

            // when & then
            create(token, body("네 번째", inDays(1), inDays(2), "PUBLIC", "나", seedFile(subjectOf(token))))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_CREATE_LIMIT"))
                    .andExpect(jsonPath("$.limit").value(3));
        }

        @Test
        void 취소된_리그는_동시_개설_수에서_빠진다() throws Exception {
            // given
            String token = newMember();
            createLeague(token, "PUBLIC");
            createLeague(token, "PUBLIC");
            String third = createLeague(token, "PUBLIC");
            mockMvc.perform(delete("/api/leagues/" + third).header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());

            // when & then
            create(token, body("다시", inDays(1), inDays(2), "PUBLIC", "나", seedFile(subjectOf(token))))
                    .andExpect(status().isAccepted());
        }
    }

    @Nested
    class 리그_문제집 {
        @Test
        void 개설자의_문제집_목록_폴더_상세_퀴즈_조회_복습_큐에_나오지_않고_리그는_읽는다() throws Exception {
            // given
            String token = newMember();
            String leagueId = createLeague(token, "PUBLIC");
            String folderId = leagueRepository.findById(leagueId).orElseThrow().getFolderId();

            // when & then — 소유자 API 는 없는 폴더처럼
            assertThat(folderIdsInList(token)).doesNotContain(folderId);
            mockMvc.perform(get("/api/quiz-folders/" + folderId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound());
            mockMvc.perform(get("/api/quiz-folders/" + folderId + "/quizzes").header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound());
            String today = mockMvc.perform(get("/api/reviews/today").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            List<String> dueQuizIds = JsonPath.read(today, "$.quizzes[*].quizId");
            List<String> leagueQuizIds = folderReader.find(folderId).orElseThrow().activeQuizzes().stream()
                    .map(LeagueFolderReader.LeagueQuiz::quizId).toList();
            assertThat(leagueQuizIds).hasSize(GENERATED);
            assertThat(dueQuizIds).doesNotContainAnyElementsOf(leagueQuizIds);
            // 복습 카드가 아예 없다
            assertThat(reviewCardService.findCards(leagueQuizIds)).isEmpty();
            // 리그 순위는 리그 문제집을 분모로 읽는다
            mockMvc.perform(get("/api/leagues/" + leagueId + "/ranking").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.totalQuizzes").value(GENERATED));
        }

        @Test
        void 시작_시각_이후에_생성이_끝나면_CANCELED_이고_폴더는_카드가_있는_일반_문제집이_된다() throws Exception {
            // given — 시작 시각이 이미 지난 준비 중 리그 + 리그 문제집으로 만들어진 폴더
            String token = newMember();
            String memberId = subjectOf(token);
            QuizFolder folder = QuizFolderFixtures.newFolder(memberId, "늦은 리그 문제집", 2);
            folder.markAsLeagueFolder();
            quizFolderRepository.save(folder);
            String jobId = UUID.randomUUID().toString();
            League league = seedMemberLeague(memberId, LeagueJoinMode.PUBLIC, today(), today().plusDays(1),
                    LeagueLifecycle.PREPARING, null, jobId);

            // when
            generationHook.onSucceeded(jobId, folder.getId());

            // then
            League found = leagueRepository.findById(league.getId()).orElseThrow();
            assertThat(found.getLifecycle()).isEqualTo(LeagueLifecycle.CANCELED);
            assertThat(found.getFolderId()).isEqualTo(folder.getId());
            assertThat(folderIdsInList(token)).contains(folder.getId());
            List<String> quizIds = folder.getQuizzes().stream().map(Quiz::getId).toList();
            assertThat(reviewCardService.findCards(quizIds)).hasSize(2);
        }

        @Test
        void 시작_시각이_지난_준비_중_리그는_조회_시_CANCELED_로_보인다() throws Exception {
            // given
            String token = newMember();
            League league = seedMemberLeague(subjectOf(token), LeagueJoinMode.PUBLIC, today(), today().plusDays(1),
                    LeagueLifecycle.PREPARING, null, UUID.randomUUID().toString());

            // when & then
            detail(token, league.getId()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));
            assertThat(listedIds(token)).doesNotContain(league.getId());
        }
    }

    @Nested
    class 취소 {
        @Test
        void 개설자가_시작_전에_취소하면_204_이고_문제집은_카드가_있는_내_문제집이_된다() throws Exception {
            // given
            String token = newMember();
            String leagueId = createLeague(token, "PUBLIC");
            String folderId = leagueRepository.findById(leagueId).orElseThrow().getFolderId();

            // when
            mockMvc.perform(delete("/api/leagues/" + leagueId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());

            // then
            detail(token, leagueId).andExpect(jsonPath("$.status").value("CANCELED"));
            assertThat(listedIds(token)).doesNotContain(leagueId);
            assertThat(folderIdsInList(token)).contains(folderId);
            List<String> quizIds = folderReader.find(folderId).orElseThrow().activeQuizzes().stream()
                    .map(LeagueFolderReader.LeagueQuiz::quizId).toList();
            assertThat(reviewCardService.findCards(quizIds)).hasSize(GENERATED);
        }

        @Test
        void 개설자는_나갈_수_없어_409_LEAGUE_CREATOR_CANNOT_LEAVE_이고_참가자로_남는다() throws Exception {
            // given
            String token = newMember();
            String leagueId = createLeague(token, "PUBLIC");

            // when & then
            mockMvc.perform(post("/api/leagues/" + leagueId + "/leave").header("Authorization", "Bearer " + token))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_CREATOR_CANNOT_LEAVE"));
            detail(token, leagueId).andExpect(jsonPath("$.joined").value(true));
        }

        @Test
        void 개설자가_아니면_403_LEAGUE_NOT_CREATOR() throws Exception {
            // given
            String leagueId = createLeague(newMember(), "PUBLIC");

            // when & then
            mockMvc.perform(delete("/api/leagues/" + leagueId).header("Authorization", "Bearer " + newMember()))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_CREATOR"));
        }

        @Test
        void 시작한_리그는_409_LEAGUE_ALREADY_STARTED_없는_리그는_404() throws Exception {
            // given
            String token = newMember();
            League running = seedMemberLeague(subjectOf(token), LeagueJoinMode.PUBLIC, today(), today().plusDays(1),
                    LeagueLifecycle.READY, seedFolder(subjectOf(token)), null);

            // when & then
            mockMvc.perform(delete("/api/leagues/" + running.getId()).header("Authorization", "Bearer " + token))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_ALREADY_STARTED"));
            mockMvc.perform(delete("/api/leagues/" + UUID.randomUUID()).header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_FOUND"));
        }
    }

    @Nested
    class 초대_코드 {
        @Test
        void 공개_리그도_초대_코드를_발급해_참가자에게_보여주고_코드로도_참가할_수_있다() throws Exception {
            // given
            String creator = newMember();
            String response = create(creator, body("공개 리그", inDays(1), inDays(3), "PUBLIC", "개설자",
                    seedFile(subjectOf(creator)))).andReturn().getResponse().getContentAsString();
            String leagueId = JsonPath.read(response, "$.leagueId");
            String code = JsonPath.read(response, "$.inviteCode");
            String member = newMember();
            join(member, leagueId, "참가자").andExpect(status().isCreated());
            String friend = newMember();

            // when & then
            assertThat(code).matches("[A-HJ-NP-Z2-9]{6}");
            detail(member, leagueId).andExpect(jsonPath("$.inviteCode").value(code));
            detail(friend, leagueId).andExpect(jsonPath("$.inviteCode").doesNotExist());
            joinByCode(friend, code, "친구").andExpect(status().isCreated())
                    .andExpect(jsonPath("$.leagueId").value(leagueId));
        }

        @Test
        void CODE_리그는_id_로_참가할_수_없고_코드로는_대소문자_무시하고_참가한다() throws Exception {
            // given
            String creator = newMember();
            String response = create(creator, body("코드 리그", inDays(1), inDays(3), "CODE", "개설자",
                    seedFile(subjectOf(creator)))).andReturn().getResponse().getContentAsString();
            String leagueId = JsonPath.read(response, "$.leagueId");
            String code = JsonPath.read(response, "$.inviteCode");
            String friend = newMember();

            // when & then
            join(friend, leagueId, "친구").andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_FOUND"));
            assertThat(listedIds(friend)).doesNotContain(leagueId);
            mockMvc.perform(get("/api/leagues/invites/" + code.toLowerCase()).header("Authorization", "Bearer " + friend))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.leagueId").value(leagueId))
                    .andExpect(jsonPath("$.title").value("코드 리그"))
                    .andExpect(jsonPath("$.participantCount").value(1))
                    .andExpect(jsonPath("$.creatorNickname").value("개설자"))
                    .andExpect(jsonPath("$.joinable").value(true))
                    .andExpect(jsonPath("$.inviteCode").doesNotExist());
            joinByCode(friend, code.toLowerCase(), "친구")
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.leagueId").value(leagueId))
                    .andExpect(jsonPath("$.nickname").value("친구"));
            assertThat(listedIds(friend)).contains(leagueId);
            joinByCode(friend, code, "친구2").andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_ALREADY_JOINED"));
        }

        @Test
        void 없는_코드와_종료_취소_리그의_코드는_404_LEAGUE_INVITE_NOT_FOUND() throws Exception {
            // given
            String token = newMember();
            String memberId = subjectOf(token);
            League ended = seedMemberLeague(memberId, LeagueJoinMode.CODE, today().minusDays(3), today().minusDays(1),
                    LeagueLifecycle.READY, seedFolder(memberId), null);
            League canceled = seedMemberLeague(memberId, LeagueJoinMode.CODE, today().plusDays(1), today().plusDays(1),
                    LeagueLifecycle.CANCELED, null, null);

            // when & then
            for (String code : List.of("ZZZZZ9", ended.getInviteCode(), canceled.getInviteCode())) {
                mockMvc.perform(get("/api/leagues/invites/" + code).header("Authorization", "Bearer " + token))
                        .andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.code").value("LEAGUE_INVITE_NOT_FOUND"));
                joinByCode(newMember(), code, "누구").andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.code").value("LEAGUE_INVITE_NOT_FOUND"));
            }
        }

        @Test
        void 진행_중인_사용자_리그도_코드로_미리보기하고_참가한다() throws Exception {
            // given
            String memberId = subjectOf(newMember());
            League running = seedMemberLeague(memberId, LeagueJoinMode.CODE, today(), today().plusDays(1),
                    LeagueLifecycle.READY, seedFolder(memberId), null);
            String friend = newMember();

            // when & then — v3.1: 사용자 리그는 진행 중에도 참가할 수 있다
            mockMvc.perform(get("/api/leagues/invites/" + running.getInviteCode()).header("Authorization", "Bearer " + friend))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("RUNNING"))
                    .andExpect(jsonPath("$.joinable").value(true));
            joinByCode(friend, running.getInviteCode(), "친구").andExpect(status().isCreated())
                    .andExpect(jsonPath("$.leagueId").value(running.getId()));
            // CODE 리그는 진행 중이어도 id 로는 404
            join(newMember(), running.getId(), "남").andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_FOUND"));
        }
    }

    @Nested
    class 진행_중_참가 {
        @Test
        void PUBLIC_사용자_리그는_진행_중에도_joinable_이고_id_로_참가한다() throws Exception {
            // given
            String creatorId = subjectOf(newMember());
            League running = seedMemberLeague(creatorId, LeagueJoinMode.PUBLIC, today(), today().plusDays(1),
                    LeagueLifecycle.READY, seedFolder(creatorId), null);
            String late = newMember();

            // when & then
            detail(late, running.getId()).andExpect(jsonPath("$.status").value("RUNNING"))
                    .andExpect(jsonPath("$.joinable").value(true));
            join(late, running.getId(), "지각생").andExpect(status().isCreated());
            detail(late, running.getId()).andExpect(jsonPath("$.joined").value(true))
                    .andExpect(jsonPath("$.joinable").value(false))
                    .andExpect(jsonPath("$.totalQuizzes").value(3)); // 늦게 와도 전체 문제
        }

        @Test
        void 운영_리그는_진행_중이면_joinable_false_이고_참가는_409() throws Exception {
            // given
            String folder = seedFolder(subjectOf(newMember()));
            League official = leagueRepository.save(League.reconstitute(UUID.randomUUID().toString(), "운영", folder,
                    "admin", LeagueJoinMode.PUBLIC, League.startOf(today()), League.endOf(today().plusDays(1)),
                    Instant.now()));
            String late = newMember();

            // when & then
            detail(late, official.getId()).andExpect(jsonPath("$.status").value("RUNNING"))
                    .andExpect(jsonPath("$.joinable").value(false));
            join(late, official.getId(), "지각생").andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_ALREADY_STARTED"));
        }

        @Test
        void 종료된_사용자_리그는_참가할_수_없다() throws Exception {
            // given
            String creatorId = subjectOf(newMember());
            League ended = seedMemberLeague(creatorId, LeagueJoinMode.PUBLIC, today().minusDays(3), today().minusDays(1),
                    LeagueLifecycle.READY, seedFolder(creatorId), null);

            // when & then
            join(newMember(), ended.getId(), "늦음").andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_ALREADY_STARTED"));
        }
    }

    @Nested
    class 바로_시작 {
        /** 저장소로 직접 시드한 바로 시작 PREPARING 리그(임시 시작 시각 = 개설 시각). */
        League seedStartNowPreparing(String creatorId, Instant endsAt, String jobId) {
            Instant now = Instant.now();
            League league = League.reconstitute(UUID.randomUUID().toString(), "바로 리그 " + UUID.randomUUID(), null,
                    creatorId, LeagueJoinMode.PUBLIC, now, endsAt, now, LeagueLifecycle.PREPARING, jobId, null, false, true);
            leagueRepository.save(league);
            participantRepository.save(LeagueParticipant.join(league.getId(), creatorId, "개설자", now));
            return league;
        }

        @Test
        void 바로_시작으로_열면_생성_성공_시각이_시작_시각이_되고_RUNNING_이다() throws Exception {
            // given
            String token = newMember();
            Instant endsAt = inDays(2);
            Instant before = Instant.now();

            // when — 시작 시각을 보내도 무시한다
            String response = create(token, body(true, inDays(-3), endsAt, "바로 리그", "PUBLIC", "개설자",
                    seedFile(subjectOf(token))))
                    .andExpect(status().isAccepted())
                    .andReturn().getResponse().getContentAsString();
            Instant after = Instant.now();
            String leagueId = JsonPath.read(response, "$.leagueId");

            // then
            League league = leagueRepository.findById(leagueId).orElseThrow();
            assertThat(league.isStartNow()).isTrue();
            assertThat(league.getLifecycle()).isEqualTo(LeagueLifecycle.READY);
            assertThat(league.getStartsAt()).isBetween(before.truncatedTo(ChronoUnit.SECONDS), after); // starts_at 은 초 단위 컬럼
            assertThat(league.getEndsAt()).isEqualTo(endsAt);
            String detail = detail(token, leagueId)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("RUNNING"))
                    .andExpect(jsonPath("$.startNow").value(true))
                    .andExpect(jsonPath("$.totalQuizzes").value(GENERATED))
                    .andReturn().getResponse().getContentAsString();
            assertThat(Instant.parse(JsonPath.read(detail, "$.startsAt"))).isEqualTo(league.getStartsAt());
            String list = mockMvc.perform(get("/api/leagues").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            Map<String, Object> item = JsonPath.<List<Map<String, Object>>>read(list,
                    "$.leagues[?(@.leagueId == '" + leagueId + "')]").getFirst();
            assertThat(item).containsEntry("startNow", true).containsEntry("status", "RUNNING");
        }

        @Test
        void 준비_중엔_startsAt_이_null_이고_startNow_가_true_다() throws Exception {
            // given
            String token = newMember();
            League league = seedStartNowPreparing(subjectOf(token), inDays(2), UUID.randomUUID().toString());

            // when
            String list = mockMvc.perform(get("/api/leagues").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

            // then
            Map<String, Object> item = JsonPath.<List<Map<String, Object>>>read(list,
                    "$.leagues[?(@.leagueId == '" + league.getId() + "')]").getFirst();
            assertThat(item).containsEntry("status", "PREPARING").containsEntry("startNow", true);
            assertThat(item.get("startsAt")).isNull();
            detail(token, league.getId()).andExpect(jsonPath("$.status").value("PREPARING"))
                    .andExpect(jsonPath("$.startNow").value(true))
                    .andExpect(jsonPath("$.startsAt").doesNotExist());
        }

        @Test
        void 종료_1시간_전_이후에_생성이_끝나면_CANCELED_이고_폴더는_일반_문제집이_된다() throws Exception {
            // given — 종료까지 30분 남은 준비 중 리그
            String token = newMember();
            String memberId = subjectOf(token);
            QuizFolder folder = QuizFolderFixtures.newFolder(memberId, "늦은 바로 리그", 2);
            folder.markAsLeagueFolder();
            quizFolderRepository.save(folder);
            String jobId = UUID.randomUUID().toString();
            League league = seedStartNowPreparing(memberId, Instant.now().plus(Duration.ofMinutes(30)), jobId);

            // when
            generationHook.onSucceeded(jobId, folder.getId());

            // then
            League found = leagueRepository.findById(league.getId()).orElseThrow();
            assertThat(found.getLifecycle()).isEqualTo(LeagueLifecycle.CANCELED);
            assertThat(found.getFolderId()).isEqualTo(folder.getId());
            assertThat(folderIdsInList(token)).contains(folder.getId());
            List<String> quizIds = folder.getQuizzes().stream().map(Quiz::getId).toList();
            assertThat(reviewCardService.findCards(quizIds)).hasSize(2);
        }

        @Test
        void 준비_중인_채로_종료_1시간_전이_지나면_조회_시_CANCELED_다() throws Exception {
            // given
            String token = newMember();
            League league = seedStartNowPreparing(subjectOf(token), Instant.now().plus(Duration.ofMinutes(50)),
                    UUID.randomUUID().toString());

            // when & then
            detail(token, league.getId()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));
            assertThat(listedIds(token)).doesNotContain(league.getId());
        }
    }

    @Nested
    class 목록_노출 {
        @Test
        void 노출_규칙대로_보인다() throws Exception {
            // given
            String me = newMember();
            String myId = subjectOf(me);
            String otherId = subjectOf(newMember());
            String folder = seedFolder(otherId);
            League officialUpcoming = leagueRepository.save(League.reconstitute(UUID.randomUUID().toString(), "운영",
                    folder, "admin", LeagueJoinMode.PUBLIC, League.startOf(today().plusDays(1)),
                    League.endOf(today().plusDays(2)), Instant.now()));
            League othersPreparing = seedMemberLeague(otherId, LeagueJoinMode.PUBLIC, today().plusDays(1),
                    today().plusDays(2), LeagueLifecycle.PREPARING, null, UUID.randomUUID().toString());
            League myPreparing = seedMemberLeague(myId, LeagueJoinMode.PUBLIC, today().plusDays(1),
                    today().plusDays(2), LeagueLifecycle.PREPARING, null, UUID.randomUUID().toString());
            League publicRunning = seedMemberLeague(otherId, LeagueJoinMode.PUBLIC, today(), today().plusDays(2),
                    LeagueLifecycle.READY, folder, null);
            League codeNotJoined = seedMemberLeague(otherId, LeagueJoinMode.CODE, today().plusDays(1),
                    today().plusDays(2), LeagueLifecycle.READY, folder, null);
            League codeJoined = seedMemberLeague(otherId, LeagueJoinMode.CODE, today(), today().plusDays(2),
                    LeagueLifecycle.READY, folder, null);
            participantRepository.save(LeagueParticipant.join(codeJoined.getId(), myId, "나", Instant.now()));
            League endedJoined = seedMemberLeague(otherId, LeagueJoinMode.PUBLIC, today().minusDays(5),
                    today().minusDays(2), LeagueLifecycle.READY, folder, null);
            participantRepository.save(LeagueParticipant.join(endedJoined.getId(), myId, "나", Instant.now()));
            League endedNotJoined = seedMemberLeague(otherId, LeagueJoinMode.PUBLIC, today().minusDays(5),
                    today().minusDays(2), LeagueLifecycle.READY, folder, null);
            League endedLongAgo = seedMemberLeague(otherId, LeagueJoinMode.PUBLIC, today().minusDays(40),
                    today().minusDays(31), LeagueLifecycle.READY, folder, null);
            participantRepository.save(LeagueParticipant.join(endedLongAgo.getId(), myId, "나", Instant.now()));
            League canceled = seedMemberLeague(myId, LeagueJoinMode.PUBLIC, today().plusDays(1), today().plusDays(2),
                    LeagueLifecycle.CANCELED, null, null);

            // when
            List<String> ids = listedIds(me);

            // then
            assertThat(ids).contains(officialUpcoming.getId(), myPreparing.getId(), publicRunning.getId(),
                    codeJoined.getId(), endedJoined.getId());
            assertThat(ids).doesNotContain(othersPreparing.getId(), codeNotJoined.getId(), endedNotJoined.getId(),
                    endedLongAgo.getId(), canceled.getId());
        }

        @Test
        void 목록_항목은_운영_리그와_사용자_리그를_구분하고_PREPARING_은_문제_수_0() throws Exception {
            // given
            String me = newMember();
            String myId = subjectOf(me);
            League official = leagueRepository.save(League.reconstitute(UUID.randomUUID().toString(), "운영",
                    seedFolder(myId), "admin", LeagueJoinMode.PUBLIC, League.startOf(today().plusDays(1)),
                    League.endOf(today().plusDays(2)), Instant.now()));
            League preparing = seedMemberLeague(myId, LeagueJoinMode.CODE, today().plusDays(1), today().plusDays(2),
                    LeagueLifecycle.PREPARING, null, UUID.randomUUID().toString());

            // when
            String response = mockMvc.perform(get("/api/leagues").header("Authorization", "Bearer " + me))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

            // then
            Map<String, Object> o = JsonPath.<List<Map<String, Object>>>read(response,
                    "$.leagues[?(@.leagueId == '" + official.getId() + "')]").getFirst();
            assertThat(o).containsEntry("official", true).containsEntry("isCreator", false)
                    .containsEntry("joinMode", "PUBLIC").containsEntry("importable", false);
            assertThat(o.get("creatorNickname")).isNull();
            Map<String, Object> p = JsonPath.<List<Map<String, Object>>>read(response,
                    "$.leagues[?(@.leagueId == '" + preparing.getId() + "')]").getFirst();
            assertThat(p).containsEntry("status", "PREPARING").containsEntry("totalQuizzes", 0)
                    .containsEntry("official", false).containsEntry("isCreator", true)
                    .containsEntry("creatorNickname", "개설자").containsEntry("inviteCode", preparing.getInviteCode())
                    .containsEntry("joined", true).containsEntry("joinable", false);
        }
    }

    // 기존 문제집으로 개설: 내 폴더를 리그 문제집으로 복사해 생성 잡·크레딧 없이 즉시 READY. 취소하면 사본만 지운다.
    @Nested
    class 기존_문제집으로_개설 {
        String bodyWithFolder(boolean startNow, Instant startsAt, Instant endsAt, String folderId) {
            return """
                    {"title": " 내 문제집 리그 ", "startNow": %s, "startsAt": %s, "endsAt": %s, "joinMode": "PUBLIC",
                     "nickname": "개설자", "folder": {"folderId": "%s"}}
                    """.formatted(startNow, json(startsAt), json(endsAt), folderId);
        }

        /** 내일 시작 3일짜리 예약 리그를 기존 폴더로 연다 → leagueId. */
        String createFromFolder(String token, String folderId) throws Exception {
            String response = create(token, bodyWithFolder(false, inDays(1), inDays(4), folderId))
                    .andExpect(status().isAccepted())
                    .andReturn().getResponse().getContentAsString();
            return JsonPath.read(response, "$.leagueId");
        }

        List<String> quizIdsOf(String folderId) {
            return folderReader.find(folderId).orElseThrow().activeQuizzes().stream()
                    .map(LeagueFolderReader.LeagueQuiz::quizId).toList();
        }

        @Test
        void 내_폴더_id_로_열면_생성_잡_없이_복사본_리그_문제집으로_즉시_READY_다() throws Exception {
            // given
            String token = newMember();
            String memberId = subjectOf(token);
            String sourceId = seedFolder(memberId);
            int before = balance(memberId);

            // when
            Instant startsAt = inDays(1);
            String response = create(token, bodyWithFolder(false, startsAt, inDays(4), sourceId))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.leagueId").isString())
                    .andExpect(jsonPath("$.jobId").doesNotExist())
                    .andExpect(jsonPath("$.inviteCode").isString())
                    .andReturn().getResponse().getContentAsString();
            String leagueId = JsonPath.read(response, "$.leagueId");

            // then — 리그는 READY·잡 없음, 폴더는 원본이 아닌 사본
            League league = leagueRepository.findById(leagueId).orElseThrow();
            assertThat(league.getLifecycle()).isEqualTo(LeagueLifecycle.READY);
            assertThat(league.getGenerationJobId()).isNull();
            assertThat(league.getFolderId()).isNotNull().isNotEqualTo(sourceId);
            detail(token, leagueId)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.title").value("내 문제집 리그"))
                    .andExpect(jsonPath("$.status").value("UPCOMING"))
                    .andExpect(jsonPath("$.startsAt").value(startsAt.toString()))
                    .andExpect(jsonPath("$.totalQuizzes").value(3))
                    .andExpect(jsonPath("$.participantCount").value(1))
                    .andExpect(jsonPath("$.myNickname").value("개설자"))
                    .andExpect(jsonPath("$.isCreator").value(true))
                    .andExpect(jsonPath("$.folderName").value("내 문제집 리그"));
            // 사본은 리그 문제집(숨김), 원본은 그대로 내 문제집
            assertThat(folderIdsInList(token)).contains(sourceId).doesNotContain(league.getFolderId());
            List<String> copiedQuizIds = quizIdsOf(league.getFolderId());
            assertThat(copiedQuizIds).hasSize(3).doesNotContainAnyElementsOf(quizIdsOf(sourceId));
            assertThat(reviewCardService.findCards(copiedQuizIds)).isEmpty();
            // 생성이 없으니 크레딧도 그대로
            assertThat(balance(memberId)).isEqualTo(before);
        }

        @Test
        void 바로_시작이면_곧바로_RUNNING_이고_남은_문제를_전부_준다() throws Exception {
            // given
            String token = newMember();
            String sourceId = seedFolder(subjectOf(token));
            Instant before = Instant.now();

            // when
            String response = create(token, bodyWithFolder(true, null, inDays(2), sourceId))
                    .andExpect(status().isAccepted())
                    .andReturn().getResponse().getContentAsString();
            String leagueId = JsonPath.read(response, "$.leagueId");

            // then
            League league = leagueRepository.findById(leagueId).orElseThrow();
            assertThat(league.isStartNow()).isTrue();
            assertThat(league.getStartsAt()).isBetween(before.truncatedTo(ChronoUnit.SECONDS), Instant.now());
            detail(token, leagueId).andExpect(jsonPath("$.status").value("RUNNING"))
                    .andExpect(jsonPath("$.startNow").value(true));
            mockMvc.perform(get("/api/leagues/" + leagueId + "/quizzes/remaining").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalQuizzes").value(3))
                    .andExpect(jsonPath("$.quizzes.length()").value(3));
        }

        @Test
        void 없는_폴더_지운_폴더_리그_문제집은_404_다() throws Exception {
            // given
            String token = newMember();
            String memberId = subjectOf(token);
            QuizFolder deleted = QuizFolderFixtures.newFolder(memberId, "지운 폴더", 2);
            quizFolderRepository.save(deleted);
            quizFolderRepository.delete(deleted);
            String leagueFolderId = leagueRepository.findById(createLeague(token, "PUBLIC")).orElseThrow().getFolderId();

            // when & then
            for (String folderId : List.of(UUID.randomUUID().toString(), deleted.getId(), leagueFolderId)) {
                create(token, bodyWithFolder(false, inDays(1), inDays(4), folderId))
                        .andExpect(status().isNotFound());
            }
        }

        @Test
        void 남의_폴더는_403_이다() throws Exception {
            // given
            String token = newMember();
            String othersFolderId = seedFolder(subjectOf(newMember()));

            // when & then
            create(token, bodyWithFolder(false, inDays(1), inDays(4), othersFolderId))
                    .andExpect(status().isForbidden());
            assertThat(leagueRepository.findOpenByCreator(subjectOf(token), Instant.now())).isEmpty();
        }

        @Test
        void 활성_문항이_없는_폴더는_400_LEAGUE_FOLDER_TOO_SMALL() throws Exception {
            // given
            String token = newMember();
            QuizFolder empty = QuizFolderFixtures.newFolder(subjectOf(token), "빈 폴더", 1);
            empty.removeQuiz(empty.getQuizzes().getFirst().getId());
            quizFolderRepository.save(empty);

            // when & then
            create(token, bodyWithFolder(false, inDays(1), inDays(4), empty.getId()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("LEAGUE_FOLDER_TOO_SMALL"))
                    .andExpect(jsonPath("$.required").value(1))
                    .andExpect(jsonPath("$.actual").value(0));
        }

        // 생성 중 폴더로 열면 그 순간의 문항만 복사돼 이후 문항이 사본에 반영되지 않는다(DEV-705) — 편집과 같은 409 로 막는다
        @Test
        void 생성_중인_폴더로_열면_409_FOLDER_GENERATING_이고_리그도_사본도_없다() throws Exception {
            // given
            String token = newMember();
            String memberId = subjectOf(token);
            String jobId = UUID.randomUUID().toString();
            String generatingId = seedGeneratingFolder(memberId, jobId);

            // when & then
            create(token, bodyWithFolder(false, inDays(1), inDays(4), generatingId))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("FOLDER_GENERATING"))
                    .andExpect(jsonPath("$.jobId").value(jobId));
            assertThat(leagueRepository.findOpenByCreator(memberId, Instant.now())).isEmpty();
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM quiz_folder WHERE member_id = ?",
                    Integer.class, memberId)).isEqualTo(1);
        }

        @Test
        void 생성이_끝난_폴더는_문항_전부를_복사해_정상_개설된다() throws Exception {
            // given
            String token = newMember();
            String sourceId = seedGeneratingFolder(subjectOf(token), UUID.randomUUID().toString());
            finishGenerating(sourceId);

            // when
            String leagueId = createFromFolder(token, sourceId);

            // then
            League league = leagueRepository.findById(leagueId).orElseThrow();
            assertThat(league.getLifecycle()).isEqualTo(LeagueLifecycle.READY);
            assertThat(quizIdsOf(league.getFolderId())).hasSize(3);
            detail(token, leagueId).andExpect(jsonPath("$.totalQuizzes").value(3));
        }

        @Test
        void folderId_와_fileIds_를_같이_보내면_400_이다() throws Exception {
            // given
            String token = newMember();
            String memberId = subjectOf(token);
            String body = """
                    {"title": "둘 다", "startNow": false, "startsAt": %s, "endsAt": %s, "joinMode": "PUBLIC",
                     "nickname": "개설자", "folder": {"folderId": "%s", "fileIds": ["%s"]}}
                    """.formatted(json(inDays(1)), json(inDays(4)), seedFolder(memberId), seedFile(memberId));

            // when & then
            create(token, body).andExpect(status().isBadRequest());
            assertThat(leagueRepository.findOpenByCreator(memberId, Instant.now())).isEmpty();
        }

        @Test
        void 동시_개설_제한은_폴더_검사보다_먼저다() throws Exception {
            // given
            String token = newMember();
            createLeague(token, "PUBLIC");
            createLeague(token, "PUBLIC");
            createLeague(token, "PUBLIC");

            // when & then — 없는 폴더 id 인데도 404 가 아니라 409
            create(token, bodyWithFolder(false, inDays(1), inDays(4), UUID.randomUUID().toString()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_CREATE_LIMIT"));
        }

        @Test
        void 시작_전에_취소하면_사본은_지워지고_원본은_그대로다() throws Exception {
            // given
            String token = newMember();
            String sourceId = seedFolder(subjectOf(token));
            String leagueId = createFromFolder(token, sourceId);
            String copyId = leagueRepository.findById(leagueId).orElseThrow().getFolderId();
            List<String> copiedQuizIds = quizIdsOf(copyId);

            // when
            mockMvc.perform(delete("/api/leagues/" + leagueId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());

            // then
            detail(token, leagueId).andExpect(jsonPath("$.status").value("CANCELED"));
            assertThat(quizFolderRepository.findIncludingLeagueById(copyId)).isEmpty();
            assertThat(folderIdsInList(token)).contains(sourceId).doesNotContain(copyId);
            assertThat(reviewCardService.findCards(copiedQuizIds)).isEmpty();
            // 취소된 리그는 동시 개설 수에서 빠져 같은 폴더로 다시 열 수 있다
            create(token, bodyWithFolder(false, inDays(1), inDays(4), sourceId)).andExpect(status().isAccepted());
        }
    }
}
