package kr.moondeuk.api.league.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueLifecycle;
import kr.moondeuk.api.league.domain.LeagueParticipant;
import kr.moondeuk.api.league.repository.LeagueParticipantRepository;
import kr.moondeuk.api.league.repository.LeagueRepository;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeS3ContentWriter;
import kr.moondeuk.api.support.FakeS3ObjectCopier;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

// 퀴즈 가져가기(리그 v3): 참가자만·ENDED 만·종료 후 30일 안·멱등. 문항·주제·개념·원본 파일(S3 복사)까지 내 일반 문제집으로.
class LeagueImportApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    LeagueRepository leagueRepository;
    @Autowired
    LeagueParticipantRepository participantRepository;
    @Autowired
    QuizFolderRepository quizFolderRepository;
    @Autowired
    TopicRepository topicRepository;
    @Autowired
    ConceptRepository conceptRepository;
    @Autowired
    ContentRepository contentRepository;
    @Autowired
    FakeS3ContentWriter s3Writer;
    @Autowired
    FakeS3ObjectCopier s3Copier;
    @Autowired
    JdbcTemplate jdbcTemplate;

    static LocalDate today() {
        return LocalDate.now(League.KST);
    }

    String newMember() throws Exception {
        return login("league-import-" + UUID.randomUUID());
    }

    /** 원본 회원의 리그 문제집 — 파일 1개(S3 객체 포함)·주제 1개·개념 1개를 가리키는 문항 2개 + 출처 없는 문항 1개. */
    record Seeded(String folderId, String fileId, String fileUrl, String topicId, String conceptId) {
    }

    Seeded seedLeagueFolder(String ownerId) {
        byte[] bytes = "원본 자료".getBytes(StandardCharsets.UTF_8);
        String fileUrl = s3Writer.upload("member/" + ownerId + "/file/" + UUID.randomUUID() + ".pdf", bytes,
                "application/pdf");
        String fileId = UUID.randomUUID().toString();
        contentRepository.save(Content.reconstitute(fileId, ownerId, "강의.pdf", FileType.PDF, bytes.length, fileUrl,
                Instant.now(), null, 2_000));
        String topicId = UUID.randomUUID().toString();
        String conceptId = UUID.randomUUID().toString();
        List<QuizCommand> commands = List.of(
                new QuizCommand("q1", "a1", List.of("a1", "b1", "c1"), fileId, "강의.pdf", SourceType.FILE)
                        .withReportMeta(topicId, conceptId, "근거 문장 1", List.of(3)),
                new QuizCommand("q2", "a2", List.of("a2", "b2", "c2"), fileId, "강의.pdf", SourceType.FILE)
                        .withReportMeta(topicId, null, "근거 문장 2", List.of(4, 5)),
                new QuizCommand("q3", "a3", List.of("a3", "b3")));
        QuizFolder folder = QuizFolder.create(ownerId, "리그 문제집",
                List.of(new QuizFolderSource(fileId, SourceType.FILE)), commands).folder();
        folder.markAsLeagueFolder();
        Instant now = Instant.now();
        topicRepository.saveAll(List.of(Topic.createWithId(topicId, folder.getId(), fileId, 0, "주제",
                "원문", KnowledgeType.FACT, now)));
        conceptRepository.saveAll(List.of(Concept.createWithId(conceptId, topicId, "개념", "정의", now)));
        quizFolderRepository.save(folder);
        return new Seeded(folder.getId(), fileId, fileUrl, topicId, conceptId);
    }

    League seedLeague(String folderId, LocalDate start, LocalDate end, boolean official) {
        League league = League.reconstitute(UUID.randomUUID().toString(), "가져갈 리그", folderId, "creator-fixture",
                LeagueJoinMode.PUBLIC, League.startOf(start), League.endOf(end), Instant.now(), LeagueLifecycle.READY,
                null, null, official);
        return leagueRepository.save(league);
    }

    League endedLeague(String folderId) {
        return seedLeague(folderId, today().minusDays(4), today().minusDays(1), false);
    }

    /** 기존 문제집으로 연(생성 잡 없는) 사용자 리그 — 개설자가 첫 참가자. 어제 끝났다. */
    League endedFolderLeague(String creatorId, String folderId) {
        League league = League.reconstitute(UUID.randomUUID().toString(), "내 문제집 리그", folderId, creatorId,
                LeagueJoinMode.PUBLIC, League.startOf(today().minusDays(4)), League.endOf(today().minusDays(1)),
                Instant.now(), LeagueLifecycle.READY, null,
                UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase(), false);
        leagueRepository.save(league);
        participantRepository.save(LeagueParticipant.join(league.getId(), creatorId, "개설자", Instant.now()));
        return league;
    }

    void participate(League league, String token) {
        participantRepository.save(LeagueParticipant.join(league.getId(), subjectOf(token),
                "참가" + UUID.randomUUID().toString().substring(0, 6), Instant.now()));
    }

    ResultActions importQuizzes(String token, String leagueId) throws Exception {
        return mockMvc.perform(post("/api/leagues/" + leagueId + "/import").header("Authorization", "Bearer " + token));
    }

    String importedFolderId(String token, String leagueId) throws Exception {
        String response = importQuizzes(token, leagueId).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.folderId");
    }

    @Nested
    class 가져가기 {
        @Test
        void 문항_주제_개념_원본_파일을_새_id_로_복사한_내_일반_문제집을_만든다() throws Exception {
            // given
            String ownerId = subjectOf(newMember());
            Seeded seeded = seedLeagueFolder(ownerId);
            League league = endedLeague(seeded.folderId());
            String token = newMember();
            String memberId = subjectOf(token);
            participate(league, token);

            // when
            String response = importQuizzes(token, league.getId())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.created").value(true))
                    .andReturn().getResponse().getContentAsString();
            String folderId = JsonPath.read(response, "$.folderId");

            // then — 내 문제집 목록에 리그 제목으로
            mockMvc.perform(get("/api/quiz-folders/" + folderId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.name").value("가져갈 리그"))
                    .andExpect(jsonPath("$.quizCount").value(3));
            // 문항: 질문·정답·근거 그대로, 출처 파일·주제·개념은 새 id
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT question, source_file_id, source_name, topic_id, concept_id, evidence_sentence FROM quiz "
                            + "WHERE folder_id = ? ORDER BY question", folderId);
            assertThat(rows).extracting(r -> r.get("question")).containsExactly("q1", "q2", "q3");
            String newFileId = (String) rows.get(0).get("source_file_id");
            String newTopicId = (String) rows.get(0).get("topic_id");
            String newConceptId = (String) rows.get(0).get("concept_id");
            assertThat(newFileId).isNotNull().isNotEqualTo(seeded.fileId());
            assertThat(newTopicId).isNotNull().isNotEqualTo(seeded.topicId());
            assertThat(newConceptId).isNotNull().isNotEqualTo(seeded.conceptId());
            assertThat(rows.get(0)).containsEntry("source_name", "강의.pdf").containsEntry("evidence_sentence", "근거 문장 1");
            assertThat(rows.get(1)).containsEntry("source_file_id", newFileId).containsEntry("topic_id", newTopicId);
            assertThat(rows.get(1).get("concept_id")).isNull();
            assertThat(rows.get(2).get("source_file_id")).isNull();
            // 주제·개념: 새 폴더·새 파일·새 주제를 가리킨다
            assertThat(jdbcTemplate.queryForMap("SELECT folder_id, file_id, title FROM topic WHERE topic_id = ?", newTopicId))
                    .containsEntry("folder_id", folderId).containsEntry("file_id", newFileId).containsEntry("title", "주제");
            assertThat(jdbcTemplate.queryForObject("SELECT topic_id FROM concept WHERE concept_id = ?", String.class,
                    newConceptId)).isEqualTo(newTopicId);
            // 파일: 내 소유 새 행 + 내 member 프리픽스로 S3 복사, 폴더 소스도 새 파일
            Content copied = contentRepository.findById(newFileId).orElseThrow();
            assertThat(copied.getMemberId()).isEqualTo(memberId);
            assertThat(copied.getName()).isEqualTo("강의.pdf");
            assertThat(copied.getLlmInputTokens()).isEqualTo(2_000);
            String key = "member/" + memberId + "/file/" + newFileId + ".pdf";
            assertThat(copied.getUrl()).endsWith(key);
            assertThat(s3Copier.copies).containsEntry(key, seeded.fileUrl());
            assertThat(s3Writer.written(copied.getUrl())).isEqualTo("원본 자료".getBytes(StandardCharsets.UTF_8));
            assertThat(jdbcTemplate.queryForList("SELECT file_id FROM quiz_folder_source WHERE folder_id = ?",
                    String.class, folderId)).containsExactly(newFileId);
            // 복습 카드: 새로 초기화(즉시 due) → 오늘의 복습에 나온다
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM review_card c JOIN quiz q ON q.quiz_id = c.quiz_id "
                    + "WHERE q.folder_id = ? AND c.due_at <= NOW(6)", Integer.class, folderId)).isEqualTo(3);
            // 원본 리그 문제집은 그대로 숨어 있다
            assertThat(jdbcTemplate.queryForObject("SELECT purpose FROM quiz_folder WHERE folder_id = ?", String.class,
                    seeded.folderId())).isEqualTo("LEAGUE");
        }

        @Test
        void 두_번째_호출은_같은_폴더를_돌려주고_복사본을_지웠으면_새로_복사한다() throws Exception {
            // given
            Seeded seeded = seedLeagueFolder(subjectOf(newMember()));
            League league = endedLeague(seeded.folderId());
            String token = newMember();
            participate(league, token);
            String first = importedFolderId(token, league.getId());

            // when & then — 멱등
            importQuizzes(token, league.getId())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folderId").value(first))
                    .andExpect(jsonPath("$.created").value(false));
            // 지우고 다시
            mockMvc.perform(delete("/api/quiz-folders/" + first).header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());
            String response = importQuizzes(token, league.getId())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.created").value(true))
                    .andReturn().getResponse().getContentAsString();
            assertThat((String) JsonPath.read(response, "$.folderId")).isNotEqualTo(first);
        }

        @Test
        void 운영_리그에서도_가져갈_수_있다() throws Exception {
            // given
            Seeded seeded = seedLeagueFolder(subjectOf(newMember()));
            League league = seedLeague(seeded.folderId(), today().minusDays(4), today().minusDays(1), true);
            String token = newMember();
            participate(league, token);

            // when & then
            importQuizzes(token, league.getId()).andExpect(status().isOk()).andExpect(jsonPath("$.created").value(true));
        }
    }

    @Nested
    class 거절 {
        @Test
        void 참가자가_아니면_403_LEAGUE_NOT_PARTICIPANT() throws Exception {
            // given
            League league = endedLeague(seedLeagueFolder(subjectOf(newMember())).folderId());

            // when & then
            importQuizzes(newMember(), league.getId()).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_PARTICIPANT"));
        }

        @Test
        void 끝나지_않은_리그는_409_LEAGUE_NOT_ENDED() throws Exception {
            // given
            String folderId = seedLeagueFolder(subjectOf(newMember())).folderId();
            League running = seedLeague(folderId, today(), today().plusDays(1), false);
            League upcoming = seedLeague(folderId, today().plusDays(1), today().plusDays(1), false);
            String token = newMember();
            participate(running, token);
            participate(upcoming, token);

            // when & then
            for (League league : List.of(running, upcoming)) {
                importQuizzes(token, league.getId()).andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("LEAGUE_NOT_ENDED"));
            }
        }

        @Test
        void 종료_후_30일이_지나면_409_LEAGUE_IMPORT_EXPIRED() throws Exception {
            // given — 종료 = (today-31)+1 00:00 KST, 30일 뒤 = 어제 00:00 → 이미 지남
            String folderId = seedLeagueFolder(subjectOf(newMember())).folderId();
            League league = seedLeague(folderId, today().minusDays(35), today().minusDays(31), false);
            String token = newMember();
            participate(league, token);

            // when & then
            importQuizzes(token, league.getId()).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_IMPORT_EXPIRED"));
        }

        @Test
        void 기존_문제집으로_연_리그의_개설자는_409_LEAGUE_CREATOR_OWNS_ORIGINAL_참가자는_가져간다() throws Exception {
            // given
            String creator = newMember();
            League league = endedFolderLeague(subjectOf(creator), seedLeagueFolder(subjectOf(creator)).folderId());
            String friend = newMember();
            participate(league, friend);

            // when & then — 개설자는 원본 문제집이 있다
            importQuizzes(creator, league.getId()).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("LEAGUE_CREATOR_OWNS_ORIGINAL"));
            assertThat(quizFolderRepository.findAllByMemberId(subjectOf(creator))).hasSize(0);
            importQuizzes(friend, league.getId()).andExpect(status().isOk());
        }

        @Test
        void 없는_리그는_404_LEAGUE_NOT_FOUND() throws Exception {
            // when & then
            importQuizzes(newMember(), UUID.randomUUID().toString()).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("LEAGUE_NOT_FOUND"));
        }
    }

    @Nested
    class 목록_항목 {
        @Test
        void 종료_리그_참가자에게_importable_마감_가져간_폴더를_싣는다() throws Exception {
            // given
            League league = endedLeague(seedLeagueFolder(subjectOf(newMember())).folderId());
            String token = newMember();
            participate(league, token);

            // when
            String before = mockMvc.perform(get("/api/leagues/" + league.getId()).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("ENDED"))
                    .andExpect(jsonPath("$.importable").value(true))
                    .andExpect(jsonPath("$.importedFolderId").doesNotExist())
                    .andReturn().getResponse().getContentAsString();
            String folderId = importedFolderId(token, league.getId());

            // then
            assertThat(Instant.parse(JsonPath.read(before, "$.importDeadline")))
                    .isEqualTo(league.getEndsAt().plus(java.time.Duration.ofDays(30)));
            String listed = mockMvc.perform(get("/api/leagues").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            Map<String, Object> item = JsonPath.<List<Map<String, Object>>>read(listed,
                    "$.leagues[?(@.leagueId == '" + league.getId() + "')]").getFirst();
            assertThat(item).containsEntry("importable", true).containsEntry("importedFolderId", folderId);
        }

        @Test
        void 기존_문제집으로_연_리그의_개설자에게는_importable_false_마감_없음_참가자는_true() throws Exception {
            // given
            String creator = newMember();
            League league = endedFolderLeague(subjectOf(creator), seedLeagueFolder(subjectOf(creator)).folderId());
            String friend = newMember();
            participate(league, friend);

            // when & then
            mockMvc.perform(get("/api/leagues/" + league.getId()).header("Authorization", "Bearer " + creator))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("ENDED"))
                    .andExpect(jsonPath("$.isCreator").value(true))
                    .andExpect(jsonPath("$.importable").value(false))
                    .andExpect(jsonPath("$.importDeadline").doesNotExist());
            mockMvc.perform(get("/api/leagues/" + league.getId()).header("Authorization", "Bearer " + friend))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.importable").value(true))
                    .andExpect(jsonPath("$.importDeadline").isString());
        }

        @Test
        void 미참가자에게는_가져가기_필드가_비어_있다() throws Exception {
            // given
            League league = endedLeague(seedLeagueFolder(subjectOf(newMember())).folderId());

            // when & then
            mockMvc.perform(get("/api/leagues/" + league.getId()).header("Authorization", "Bearer " + newMember()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.importable").value(false))
                    .andExpect(jsonPath("$.importDeadline").doesNotExist())
                    .andExpect(jsonPath("$.importedFolderId").doesNotExist());
        }
    }
}
