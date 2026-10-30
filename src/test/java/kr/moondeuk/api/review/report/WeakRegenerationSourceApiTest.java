package kr.moondeuk.api.review.report;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEV-679 재생성 퀴즈 출처 — 재생성 세트에도 개념이 나온 원본 콘텐츠의 sourceFileId·sourceName·sourceType 이 붙는다.
 *
 * <p>기본 시드의 퀴즈 4개는 전부 file-1 / "소스" / FILE 출처 스냅샷을 갖고, 주제 A·B 모두 file-1 에서 왔다.
 */
class WeakRegenerationSourceApiTest extends WeakRegenerationApiTestSupport {

    @Autowired
    ContentRepository contentRepository;

    @Test
    void 재생성_퀴즈는_개념이_나온_원본_콘텐츠의_출처를_이어받는다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-source-single");

        regenerateAccepted(seed.token(), seed);

        List<Map<String, Object>> quizzes = folderQuizzes(seed.token(), seed.folderId());
        assertThat(quizzes).isNotEmpty();
        for (Map<String, Object> quiz : quizzes) {
            assertThat(quiz.get("sourceName")).as("sourceName of %s", quiz.get("quizId")).isEqualTo("소스");
            assertThat(quiz.get("sourceType")).as("sourceType of %s", quiz.get("quizId")).isEqualTo("FILE");
        }
        List<Map<String, Object>> queue = folderQueue(seed.token(), seed.folderId());
        assertThat(queue).hasSize(quizzes.size());
        for (Map<String, Object> quiz : queue) {
            assertThat(quiz.get("sourceFileId")).as("sourceFileId of %s", quiz.get("quizId")).isEqualTo("file-1");
            assertThat(quiz.get("sourceName")).isEqualTo("소스");
            assertThat(quiz.get("sourceType")).isEqualTo("FILE");
        }
    }

    @Test
    void 복수_파일_폴더는_개념마다_제_파일의_출처가_붙는다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-source-multi");
        // 주제B(q3·q4)는 file-2 에서 왔다 — 옛 퀴즈의 스냅샷도 그에 맞춘다
        String topicB = topicIdOf(seed.quizzes().get(2).getId());
        jdbcTemplate.update("UPDATE topic SET file_id = 'file-2' WHERE topic_id = ?", topicB);
        jdbcTemplate.update("UPDATE quiz SET source_file_id = 'file-2', source_name = '소스2' WHERE topic_id = ?",
                topicB);

        regenerateAccepted(seed.token(), seed);

        List<Map<String, Object>> queue = folderQueue(seed.token(), seed.folderId());
        assertThat(queue).isNotEmpty();
        boolean sawA = false;
        boolean sawB = false;
        for (Map<String, Object> quiz : queue) {
            String topicId = topicIdOf((String) quiz.get("quizId"));
            if (topicB.equals(topicId)) {
                sawB = true;
                assertThat(quiz.get("sourceFileId")).isEqualTo("file-2");
                assertThat(quiz.get("sourceName")).isEqualTo("소스2");
            } else {
                sawA = true;
                assertThat(quiz.get("sourceFileId")).isEqualTo("file-1");
                assertThat(quiz.get("sourceName")).isEqualTo("소스");
            }
            assertThat(quiz.get("sourceType")).isEqualTo("FILE");
        }
        assertThat(sawA).as("주제A 재생성 문항").isTrue();
        assertThat(sawB).as("주제B 재생성 문항").isTrue();
    }

    @Test
    void 옛_퀴즈에_출처_스냅샷이_없으면_콘텐츠_행에서_노션_출처를_채운다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-source-content");
        String memberId = subjectOf(seed.token());
        Content notion = contentRepository.save(Content.createFromNotion(UUID.randomUUID().toString(), memberId,
                "운영체제 3장", FileType.MD, 10, "https://test-bucket.s3.us-east-1.amazonaws.com/notion/x.md",
                "page-" + UUID.randomUUID()));
        jdbcTemplate.update("UPDATE topic SET file_id = ? WHERE folder_id = ?", notion.getId(), seed.folderId());
        jdbcTemplate.update("UPDATE quiz SET source_file_id = NULL, source_name = NULL, source_type = NULL "
                + "WHERE folder_id = ?", seed.folderId());

        regenerateAccepted(seed.token(), seed);

        List<Map<String, Object>> queue = folderQueue(seed.token(), seed.folderId());
        assertThat(queue).isNotEmpty();
        for (Map<String, Object> quiz : queue) {
            assertThat(quiz.get("sourceFileId")).isEqualTo(notion.getId());
            assertThat(quiz.get("sourceName")).isEqualTo("운영체제 3장");
            assertThat(quiz.get("sourceType")).isEqualTo("NOTION");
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

    private List<Map<String, Object>> folderQueue(String token, String folderId) throws Exception {
        String body = mockMvc.perform(get("/api/reviews/folders/" + folderId + "/queue")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.quizzes");
    }


    private String topicIdOf(String quizId) {
        return jdbcTemplate.queryForObject("SELECT topic_id FROM quiz WHERE quiz_id = ?", String.class, quizId);
    }
}
