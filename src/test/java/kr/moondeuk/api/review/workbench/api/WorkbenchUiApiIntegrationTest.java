package kr.moondeuk.api.review.workbench.api;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 개발자 콘솔이 쓰는 보조 API — 설정(무인증)·내 파일 목록(인증, fileType 생략 시 마크다운) + 구 /workbench 정적 페이지 제거 검증
class WorkbenchUiApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    ContentRepository contentRepository;

    private void seed(String memberId, String name, FileType type) {
        contentRepository.save(Content.create(UUID.randomUUID().toString(), memberId, name, type, 10L,
                "https://test-bucket.s3.us-east-1.amazonaws.com/" + UUID.randomUUID()));
    }

    @Nested
    class 설정 {

        @Test
        void 구글_클라이언트_ID와_등록된_파이프라인을_인증_없이_반환한다() throws Exception {
            mockMvc.perform(get("/api/dev/config"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.googleClientId").value("test-workbench-client-id.apps.googleusercontent.com"))
                    .andExpect(jsonPath("$.pipelines", hasItems("baseline", "cluster", "semantic")))
                    .andExpect(jsonPath("$.pipelines", not(hasItem("refine"))))
                    // 예산 기본값은 운영 클러스터 생성 예산(app.review.generation.cluster.total-budget)과 같다
                    .andExpect(jsonPath("$.defaultTotalBudget").value(20))
                    .andExpect(jsonPath("$.defaultSummaryModel").value("test.summary-model"))
                    .andExpect(jsonPath("$.summaryModels", hasItems("test.summary-model", "other.summary-model")))
                    .andExpect(jsonPath("$.generationModels", hasItems("test.generation-model", "openai:test.generation-model")))
                    .andExpect(jsonPath("$.defaultGenerationModel").value("us.anthropic.claude-sonnet-4-5-20250929-v1:0"))
                    .andExpect(jsonPath("$.transcribeModels", hasItems("test.transcribe-model", "other.transcribe-model")))
                    .andExpect(jsonPath("$.defaultTranscribeModel").value("test.transcribe-model"));
        }
    }

    @Nested
    class 구_dev_경로 {

        @Test
        void 구_dev_경로는_더_이상_열리지_않는다() throws Exception {
            // given — 콘솔은 /workbench 로 서빙된다(ALB 허용 목록). /dev 는 핸들러·permitAll 모두 없다
            String token = login("sub-console-old-dev-path");

            // when & then — 무인증은 401, 인증해도 정적 파일이 없어 404
            mockMvc.perform(get("/dev/index.html")).andExpect(status().isUnauthorized());
            mockMvc.perform(get("/dev/index.html").header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound());
            mockMvc.perform(get("/dev")).andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class 파일_목록 {

        @Test
        void 형식_생략_시_마크다운만_반환한다() throws Exception {
            // given
            String token = login("sub-workbench-files");
            String me = subjectOf(token);
            seed(me, "노트.md", FileType.MD);
            seed(me, "강의.pdf", FileType.PDF);
            seed("someone-else", "남의노트.md", FileType.MD);

            // when & then
            mockMvc.perform(get("/api/dev/workbench/files").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.files.length()").value(1))
                    .andExpect(jsonPath("$.files[0].name").value("노트.md"))
                    .andExpect(jsonPath("$.files[0].fileId").isNotEmpty())
                    .andExpect(jsonPath("$.files[0].fileSize").value(10));
        }

        @Test
        void 파일_형식을_지정하면_그_형식만_반환한다() throws Exception {
            // given
            String token = login("sub-workbench-files-pdf");
            String me = subjectOf(token);
            seed(me, "노트.md", FileType.MD);
            seed(me, "강의.pdf", FileType.PDF);

            // when & then
            mockMvc.perform(get("/api/dev/workbench/files").param("fileType", "PDF")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.files.length()").value(1))
                    .andExpect(jsonPath("$.files[0].name").value("강의.pdf"));
        }

        @Test
        void 인증_없이는_401() throws Exception {
            mockMvc.perform(get("/api/dev/workbench/files")).andExpect(status().isUnauthorized());
        }
    }
}
