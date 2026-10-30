package kr.moondeuk.api.review.workbench.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeS3ContentReader;

// 문장 청킹 미리보기 API(추적 탭) — 실 S3·임베딩 호출 금지: S3 는 페이크 등록 바이트, 임베딩은 항상 같은 벡터(거리 0 → 컷 없음).
class SentenceSplitPreviewApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    private String seedMarkdown(String memberId, String markdown) {
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/"
                + UUID.randomUUID() + ".md";
        s3ContentReader.register(url, markdown.getBytes(StandardCharsets.UTF_8));
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, "노트.md", FileType.MD, 42L, url));
        return content.getId();
    }

    @Nested
    class 문장_청킹_미리보기 {

        @Test
        void 문장_거리_컷_청크를_추적_가능한_형태로_반환한다() throws Exception {
            // given — 문장 3개(단락 2개). 페이크 임베딩은 거리 0 → 임계 0 을 넘는 경계 없음 → 청크 1개
            String token = login("sub-sentence-ok");
            String fileId = seedMarkdown(subjectOf(token), "첫 문장입니다. 둘째 문장입니다.\n\n셋째 문장입니다.");

            // when & then
            mockMvc.perform(post("/api/dev/previews/sentence-split")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "minFragmentChars": 1, "percentile": 50}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.fileType").value("MD"))
                    .andExpect(jsonPath("$.transcribeModelId").doesNotExist())
                    .andExpect(jsonPath("$.sourceChunkCount").value(1))
                    .andExpect(jsonPath("$.sentenceCount").value(3))
                    .andExpect(jsonPath("$.chunkCount").value(1))
                    .andExpect(jsonPath("$.percentile").value(50.0))
                    .andExpect(jsonPath("$.threshold").value(0.0))
                    .andExpect(jsonPath("$.window").value(1))
                    .andExpect(jsonPath("$.minFragmentChars").value(1))
                    .andExpect(jsonPath("$.distances.length()").value(2))
                    .andExpect(jsonPath("$.finalCuts.length()").value(0))
                    .andExpect(jsonPath("$.sentences.length()").value(3))
                    .andExpect(jsonPath("$.sentences[0].index").value(0))
                    .andExpect(jsonPath("$.sentences[0].sourceChunk").value(0))
                    .andExpect(jsonPath("$.sentences[0].text").value("첫 문장입니다."))
                    .andExpect(jsonPath("$.sentences[0].chars").value(8))
                    .andExpect(jsonPath("$.sentences[0].distanceToNext").value(0.0))
                    .andExpect(jsonPath("$.sentences[0].cut").value(false))
                    .andExpect(jsonPath("$.sentences[2].distanceToNext").doesNotExist())
                    .andExpect(jsonPath("$.chunks.length()").value(1))
                    .andExpect(jsonPath("$.chunks[0].index").value(1))
                    .andExpect(jsonPath("$.chunks[0].sentenceStart").value(0))
                    .andExpect(jsonPath("$.chunks[0].sentenceEnd").value(3))
                    .andExpect(jsonPath("$.chunks[0].sourceChunks[0]").value(0))
                    .andExpect(jsonPath("$.chunks[0].text").value("첫 문장입니다.\n둘째 문장입니다.\n셋째 문장입니다."));
        }

        @Test
        void 없는_파일은_404다() throws Exception {
            // given
            String token = login("sub-sentence-404");

            // when & then
            mockMvc.perform(post("/api/dev/previews/sentence-split")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "no-such-file"}
                                    """))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 토큰이_없으면_401이다() throws Exception {
            // when & then
            mockMvc.perform(post("/api/dev/previews/sentence-split")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "x"}
                                    """))
                    .andExpect(status().isUnauthorized());
        }
    }
}
