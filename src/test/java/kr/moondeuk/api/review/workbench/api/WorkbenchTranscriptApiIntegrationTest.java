package kr.moondeuk.api.review.workbench.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.transcribe.PdfTranscript;
import kr.moondeuk.api.review.generation.infrastructure.ai.transcribe.PdfTranscriptStore;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakePdfTranscriptStore;
import kr.moondeuk.api.support.FakeS3ContentWriter;

// 텍스트 변환 결과 → md 파일 저장 — 캐시된 전사(프로필 = 창 2·겹침 1·테스트 변환 모델·파일 크기)를 빈 줄로 이어 본인의 md 로 저장하고,
// 그 md 가 워크벤치 파일 목록(MD)에 나타난다. 실 S3·LLM 호출 없음(페이크 저장소·페이크 S3 쓰기)
class WorkbenchTranscriptApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    private ContentRepository contentRepository;
    @Autowired
    private PdfTranscriptStore transcriptStore;
    @Autowired
    private S3ContentWriter s3ContentWriter;

    private FakePdfTranscriptStore fakeStore;
    private FakeS3ContentWriter fakeWriter;

    @BeforeEach
    void setUp() {
        fakeStore = (FakePdfTranscriptStore) transcriptStore;
        fakeWriter = (FakeS3ContentWriter) s3ContentWriter;
        fakeStore.clear();
        fakeWriter.reset();
    }

    private Content seedPdfWithTranscript(String memberId) {
        Content pdf = contentRepository.save(Content.create(UUID.randomUUID().toString(), memberId, "세계사.pdf",
                FileType.PDF, 4321L, "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/x.pdf"));
        // 프로필 규칙은 PdfTranscriptionService.profileOf 와 같다 — 테스트 설정: pages-per-chunk 2, overlap 1, model test.transcribe-model
        fakeStore.save(memberId, pdf.getId(), "v2-p2-o1-test.transcribe-model-4321",
                new PdfTranscript("test.transcribe-model", 2, 1, List.of(
                        new PdfTranscript.Page(1, 2, "# 1장 고대\n문명의 시작  \n"),
                        new PdfTranscript.Page(2, 3, "## 메소포타미아\n강 사이의 땅"))));
        fakeStore.saveCount = 0; // 시드 저장은 세지 않는다 — 이후 save 가 있으면 캐시 미스로 재변환한 것
        return pdf;
    }

    @Test
    void 캐시된_전사를_빈_줄로_이어_md_파일로_저장하고_파일_목록에_나타난다() throws Exception {
        String token = login("sub-transcript-save");
        Content pdf = seedPdfWithTranscript(subjectOf(token));

        mockMvc.perform(post("/api/dev/workbench/files/" + pdf.getId() + "/transcript-markdown")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileId").isNotEmpty())
                .andExpect(jsonPath("$.name").value("세계사.전사.md"));

        assertThat(fakeWriter.lastTextKey).isEqualTo("member/" + subjectOf(token) + "/file/세계사.전사.md");
        assertThat(fakeWriter.lastTextContent).isEqualTo("# 1장 고대\n문명의 시작\n\n## 메소포타미아\n강 사이의 땅");
        assertThat(fakeStore.saveCount).as("캐시를 맞춰 재변환 없음").isZero();

        mockMvc.perform(get("/api/dev/workbench/files?fileType=MD").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.files[?(@.name == '세계사.전사.md')]").isNotEmpty());
    }

    @Test
    void 같은_파일을_두_번_저장하면_md_레코드는_하나만_남는다() throws Exception {
        String token = login("sub-transcript-twice");
        Content pdf = seedPdfWithTranscript(subjectOf(token));

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/dev/workbench/files/" + pdf.getId() + "/transcript-markdown")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk());
        }

        List<Content> mds = contentRepository.findAllByMemberIdAndFileType(subjectOf(token), FileType.MD);
        assertThat(mds).filteredOn(c -> c.getName().equals("세계사.전사.md")).hasSize(1);
    }

    @Test
    void 남의_파일은_403_md_파일은_400_없는_파일은_404() throws Exception {
        String owner = login("sub-transcript-owner");
        String other = login("sub-transcript-other");
        Content pdf = seedPdfWithTranscript(subjectOf(owner));
        Content md = contentRepository.save(Content.create(UUID.randomUUID().toString(), subjectOf(owner), "노트.md",
                FileType.MD, 1L, "https://test-bucket.s3.us-east-1.amazonaws.com/member/x/노트.md"));

        mockMvc.perform(post("/api/dev/workbench/files/" + pdf.getId() + "/transcript-markdown")
                        .header("Authorization", "Bearer " + other))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/dev/workbench/files/" + md.getId() + "/transcript-markdown")
                        .header("Authorization", "Bearer " + owner))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/dev/workbench/files/missing/transcript-markdown")
                        .header("Authorization", "Bearer " + owner))
                .andExpect(status().isNotFound());
    }
}
