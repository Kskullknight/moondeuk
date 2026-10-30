package kr.moondeuk.api.review.report;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEV-680 폴더 퀴즈 응답의 topicId — 리포트 상세 topics[].topicId 와 같은 값이라 재생성 완료 확인창이 "어느 주제에서 몇 문항"을 집계할 수 있다.
 * 주제 없는 퀴즈(V18 이전·수동 추가)는 null.
 */
class FolderQuizTopicIdApiTest extends WeakRegenerationApiTestSupport {

    @Test
    void 폴더_퀴즈_목록과_단건의_topicId는_리포트_주제_id와_같고_주제_없는_퀴즈는_null이다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-quiz-topic-id");
        Quiz legacy = seed.quizzes().get(3);
        jdbcTemplate.update("UPDATE quiz SET topic_id = NULL, concept_id = NULL WHERE quiz_id = ?", legacy.getId());
        Set<String> reportTopicIds = reportTopicIds(seed.token(), seed.reportId());
        assertThat(reportTopicIds).hasSize(2);

        List<Map<String, Object>> quizzes = folderQuizzes(seed.token(), seed.folderId());
        assertThat(quizzes).hasSize(4);
        for (Map<String, Object> quiz : quizzes) {
            assertThat(quiz).as("quiz %s", quiz.get("quizId")).containsKey("topicId");
            if (legacy.getId().equals(quiz.get("quizId"))) {
                assertThat(quiz.get("topicId")).isNull();
            } else {
                assertThat(reportTopicIds).contains((String) quiz.get("topicId"));
            }
        }
        mockMvc.perform(get("/api/quiz-folders/" + seed.folderId() + "/quizzes/" + seed.quizzes().get(0).getId())
                        .header("Authorization", "Bearer " + seed.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.topicId").value(topicIdOf(seed.quizzes().get(0).getId())));
    }

    @Test
    void 재생성_뒤_새_퀴즈의_topicId는_모두_리포트_주제_id_안에_있다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-topic-id");
        Set<String> reportTopicIds = reportTopicIds(seed.token(), seed.reportId());

        regenerateAccepted(seed.token(), seed);

        List<Map<String, Object>> quizzes = folderQuizzes(seed.token(), seed.folderId());
        assertThat(quizzes).isNotEmpty();
        for (Map<String, Object> quiz : quizzes) {
            assertThat(reportTopicIds).as("quiz %s", quiz.get("quizId")).contains((String) quiz.get("topicId"));
        }
    }

    // --- 조회 ---

    private List<Map<String, Object>> folderQuizzes(String token, String folderId) throws Exception {
        String body = mockMvc.perform(get("/api/quiz-folders/" + folderId + "/quizzes")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.quizzes");
    }


    private Set<String> reportTopicIds(String token, String reportId) throws Exception {
        String body = detail(token, reportId).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        // 주제 없는 퀴즈가 있으면 리포트는 topicId null 묶음을 하나 더 낸다 — 주제 id 만 모은다
        List<String> ids = JsonPath.read(body, "$.topics[*].topicId");
        Set<String> topicIds = new HashSet<>(ids);
        topicIds.remove(null);
        return topicIds;
    }

    private String topicIdOf(String quizId) {
        return jdbcTemplate.queryForObject("SELECT topic_id FROM quiz WHERE quiz_id = ?", String.class, quizId);
    }
}
