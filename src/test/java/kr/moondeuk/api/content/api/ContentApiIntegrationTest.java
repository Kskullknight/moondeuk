package kr.moondeuk.api.content.api;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;
import kr.moondeuk.api.content.infrastructure.notion.RemoteImageDownloader;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeRemoteImageDownloader;
import kr.moondeuk.api.support.FakeS3ContentReader;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfFixtures;
import kr.moondeuk.api.content.infrastructure.S3.S3ObjectReader;
import kr.moondeuk.api.support.FakeS3ContentWriter;
import kr.moondeuk.api.support.FakeS3ObjectReader;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import kr.moondeuk.api.support.FakeS3UploadUrlIssuer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 실 S3 호출 금지 — S3ContentWriter/S3UploadUrlIssuer는 ApiTestConfig의 페이크 빈을 쓴다.
// presign→S3 PUT(외부)→complete 2단계 흐름을 컨트롤러 경계에서 검증한다.
class ContentApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    S3UploadUrlIssuer uploadUrlIssuer;

    @Autowired
    S3ContentWriter contentWriter;

    @Autowired
    RemoteImageDownloader imageDownloader;

    @Autowired
    S3ObjectReader objectReader;

    // 업로드 때 토큰 측정(DEV-645)이 저장된 객체를 URL로 다시 읽는다
    @Autowired
    FakeS3ContentReader contentReader;

    @Autowired
    ContentRepository contentRepository;

    FakeS3UploadUrlIssuer fakeIssuer;
    FakeS3ContentWriter fakeWriter;
    FakeRemoteImageDownloader fakeDownloader;
    FakeS3ObjectReader fakeReader;

    @BeforeEach
    void resetFakes() {
        fakeIssuer = (FakeS3UploadUrlIssuer) uploadUrlIssuer;
        fakeIssuer.reset();
        fakeWriter = (FakeS3ContentWriter) contentWriter;
        fakeWriter.reset();
        fakeDownloader = (FakeRemoteImageDownloader) imageDownloader;
        fakeDownloader.reset();
        fakeReader = (FakeS3ObjectReader) objectReader;
        fakeReader.reset();
    }

    // 큐잉된 노션 응답이 다른 테스트로 새지 않도록 실패 시에도 정리한다
    @AfterEach
    void resetNotion() {
        NOTION.reset();
    }

    @Nested
    class 노션_페이지_업로드 {

        @Test
        void 노션_페이지를_업로드하면_201과_fileId_토큰_비례_크레딧을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-notion-upload");
            String connectionId = connect(accessToken);

            // when & then
            MvcResult result = mockMvc.perform(post("/api/content/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"connectionId\":\"" + connectionId + "\",\"notionPageId\":\"root-1\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.fileId").isNotEmpty())
                    .andExpect(jsonPath("$.fileType").value("MD"))
                    .andExpect(jsonPath("$.credits").value(1))
                    .andReturn();
            // 생성 요청이 과금에 쓰는 토큰이 저장돼 있다(DEV-645)
            String fileId = JsonPath.read(result.getResponse().getContentAsString(), "$.fileId");
            assertThat(contentRepository.findById(fileId).orElseThrow().getLlmInputTokens()).isPositive();
        }

        @Test
        void 본문_블록이_없는_페이지를_업로드하면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-notion-empty");
            String connectionId = connect(accessToken);
            NOTION.enqueueError("/v1/pages/root-1/markdown", 200, """
                    {"object": "page_markdown", "id": "root-1", "markdown": "",
                     "truncated": false, "unknown_block_ids": []}
                    """);

            // when & then
            mockMvc.perform(post("/api/content/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"connectionId\":\"" + connectionId + "\",\"notionPageId\":\"root-1\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("NOTION_PAGE_EMPTY"))
                    .andExpect(jsonPath("$.detail").value("노션 페이지에 학습할 콘텐츠가 없습니다. pageId=root-1"));
        }

        @Test
        void 마크다운_S3_저장이_실패하면_502와_STORAGE_FAILED_코드를_반환한다() throws Exception {
            // given — 우리↔S3 구간 실패는 사용자 입력 문제가 아니므로 502로 구분한다
            String accessToken = login("sub-notion-storage-failed");
            String connectionId = connect(accessToken);
            fakeWriter.failTextUpload = true;

            // when & then
            mockMvc.perform(post("/api/content/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"connectionId\":\"" + connectionId + "\",\"notionPageId\":\"root-1\"}"))
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.code").value("STORAGE_FAILED"));
        }

        @Test
        void 권한이_없어_읽지_못한_블록이_있으면_400과_노션_링크를_반환한다() throws Exception {
            // given - 후속 조회가 404면 그 블록은 연결에 권한이 없다는 뜻이다
            String accessToken = login("sub-notion-incomplete");
            String connectionId = connect(accessToken);
            NOTION.enqueueError("/v1/pages/root-1/markdown", 200, """
                    {"object": "page_markdown", "id": "root-1",
                     "markdown": "앞부분<unknown url=\\"https://notion.so/p/abc#def456\\"/>",
                     "truncated": true, "unknown_block_ids": ["def456"]}
                    """);
            NOTION.enqueueError("/v1/pages/def456/markdown", 404, "{\"code\":\"object_not_found\"}");

            // when & then - 블록 ID가 아니라 노션 주소를 줘야 사용자가 권한을 열 수 있다
            mockMvc.perform(post("/api/content/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"connectionId\":\"" + connectionId + "\",\"notionPageId\":\"root-1\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("NOTION_PAGE_INCOMPLETE"))
                    .andExpect(jsonPath("$.unresolvedCount").value(1))
                    .andExpect(jsonPath("$.inaccessibleUrls[0]").value("https://notion.so/p/abc#def456"));
        }

        @Test
        void 같은_노션_페이지를_두_번_업로드하면_둘_다_201이고_같은_fileId를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-notion-reupload");
            String connectionId = connect(accessToken);
            String body = "{\"connectionId\":\"" + connectionId + "\",\"notionPageId\":\"root-1\"}";
            MvcResult first = mockMvc.perform(post("/api/content/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isCreated())
                    .andReturn();
            String firstFileId = JsonPath.read(first.getResponse().getContentAsString(), "$.fileId");

            // when & then
            mockMvc.perform(post("/api/content/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.fileId").value(firstFileId));
        }

        @Test
        void 수집_전이라_캐시에_없는_페이지도_노션_단건_조회_폴백으로_업로드된다() throws Exception {
            // given - 온보딩 레이스 재현: sync가 캐시에 담은 적 없는 페이지 id로 바로 업로드한다
            String accessToken = login("sub-notion-fallback");
            String connectionId = connect(accessToken);
            NOTION.enqueueError("/v1/pages/onboarding-1", 200, """
                    {"object": "page", "id": "onboarding-1", "archived": false, "in_trash": false,
                     "icon": {"type": "emoji", "emoji": "🚀"},
                     "properties": {"Name": {"type": "title", "title": [{"plain_text": "온보딩 정리"}]}}}
                    """);

            // when & then
            mockMvc.perform(post("/api/content/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"connectionId\":\"" + connectionId + "\",\"notionPageId\":\"onboarding-1\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.fileId").isNotEmpty())
                    .andExpect(jsonPath("$.fileType").value("MD"));
            assertThat(fakeWriter.lastTextKey).endsWith("/notion/onboarding-1.md");
        }

        @Test
        void 캐시에도_노션에도_없는_페이지는_404를_반환한다() throws Exception {
            // given - FakeNotionServer는 모르는 경로에 404를 준다 = 노션에도 없는 페이지
            String accessToken = login("sub-notion-fallback-miss");
            String connectionId = connect(accessToken);

            // when & then
            mockMvc.perform(post("/api/content/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"connectionId\":\"" + connectionId + "\",\"notionPageId\":\"ghost-1\"}"))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.detail").value("노션에서 찾을 수 없는 페이지입니다: ghost-1"));
        }

        @Test
        void 이미지가_있는_페이지는_이미지를_이관하고_본문_URL을_우리_S3로_치환한다() throws Exception {
            // given
            String accessToken = login("sub-notion-image");
            String connectionId = connect(accessToken);
            String notionImageUrl =
                    "https://prod-files-secure.s3.us-west-2.amazonaws.com/ws/block/pic.png?X-Amz-Expires=3600";
            // 실제 ImageIoImageFitter가 디코드하므로 진짜 PNG여야 한다 — 가짜 바이트는 OTHER로 강등된다
            fakeDownloader.serve(notionImageUrl, realPng(), "image/png");
            NOTION.enqueueError("/v1/pages/root-1/markdown", 200, """
                    {"object": "page_markdown", "id": "root-1",
                     "markdown": "# 노트\\n\\n![도표](%s)",
                     "truncated": false, "unknown_block_ids": []}
                    """.formatted(notionImageUrl));

            // when & then
            mockMvc.perform(post("/api/content/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"connectionId\":\"" + connectionId + "\",\"notionPageId\":\"root-1\"}"))
                    .andExpect(status().isCreated());
            // 저장된 본문에는 만료될 노션 URL이 남지 않는다
            assertThat(fakeWriter.lastTextContent).doesNotContain("prod-files-secure");
            assertThat(fakeWriter.lastTextContent).contains("/notion-image/root-1/0.png");
            assertThat(fakeWriter.binaryObjects.keySet())
                    .anySatisfy(key -> assertThat(key)
                            .startsWith("member/")
                            .endsWith("/notion-image/root-1/0.png"));
        }

        @Test
        void 이미지_이관에_실패하면_502와_사유를_반환한다() throws Exception {
            // given — 다운로더에 등록하지 않은 URL이라 다운로드가 실패한다
            String accessToken = login("sub-notion-image-fail");
            String connectionId = connect(accessToken);
            NOTION.enqueueError("/v1/pages/root-1/markdown", 200, """
                    {"object": "page_markdown", "id": "root-1",
                     "markdown": "![](https://prod-files-secure.s3.us-west-2.amazonaws.com/ws/block/gone.png)",
                     "truncated": false, "unknown_block_ids": []}
                    """);

            // when & then
            mockMvc.perform(post("/api/content/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"connectionId\":\"" + connectionId + "\",\"notionPageId\":\"root-1\"}"))
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.code").value("NOTION_IMAGE_RELOCATION_FAILED"))
                    .andExpect(jsonPath("$.reason").value("download_failed"))
                    .andExpect(jsonPath("$.imageOrder").value(0));
        }

        byte[] realPng() throws Exception {
            java.awt.image.BufferedImage image =
                    new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", out);
            return out.toByteArray();
        }

        // --- ConnectionApiIntegrationTest와 동일한 연동 헬퍼 (클래스 간 공유 설정 금지 규칙에 따라 복사) ---

        String issueState(String accessToken) throws Exception {
            MvcResult result = mockMvc.perform(get("/api/connections/notion/authorize-url")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andReturn();
            String url = JsonPath.read(result.getResponse().getContentAsString(), "$.authorizeUrl");
            return url.substring(url.indexOf("state=") + "state=".length());
        }

        String connect(String accessToken) throws Exception {
            String state = issueState(accessToken);
            MvcResult callback = mockMvc.perform(get("/api/connections/notion/callback")
                            .param("code", "auth-code-1")
                            .param("state", state))
                    .andExpect(status().isOk())
                    .andReturn();
            String body = callback.getResponse().getContentAsString();
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("href=\"(moondeuk://[^\"]+)\"").matcher(body);
            assertThat(matcher.find()).as("본문에 moondeuk:// 딥링크 href가 있어야 함").isTrue();
            String appLink = matcher.group(1);
            assertThat(appLink).contains("status=success");
            return appLink.substring(appLink.indexOf("connectionId=") + "connectionId=".length());
        }
    }

    @Nested
    class 파일_업로드_프리사인드 {

        @Test
        void presign은_201과_contentId_uploadUrl을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-presign");

            // when & then
            mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"note.md\",\"contentType\":\"text/markdown\",\"fileSize\":1024}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.contentId").isNotEmpty())
                    .andExpect(jsonPath("$.uploadUrl").isNotEmpty())
                    .andExpect(jsonPath("$.expiresInSeconds").value(300));
        }

        @Test
        void presign은_지원하지_않는_확장자면_400과_에러_코드_허용_확장자_목록을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-presign-bad");

            // when & then
            mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"archive.zip\",\"contentType\":\"application/zip\",\"fileSize\":1024}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("UNSUPPORTED_FILE_TYPE"))
                    .andExpect(jsonPath("$.fileName").value("archive.zip"))
                    .andExpect(jsonPath("$.allowedExtensions[0]").value("md"))
                    .andExpect(jsonPath("$.allowedExtensions[1]").value("pdf"))
                    .andExpect(jsonPath("$.allowedExtensions[2]").value("txt"))
                    .andExpect(jsonPath("$.allowedExtensions[3]").value("doc"))
                    .andExpect(jsonPath("$.allowedExtensions[4]").value("docx"));
        }

        @Test
        void presign은_크기_한도를_넘으면_400과_에러_코드_기준값_초과값을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-presign-oversize");

            // when & then
            mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"big.pdf\",\"contentType\":\"application/pdf\",\"fileSize\":4718593}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("SOURCE_SIZE_EXCEEDED"))
                    .andExpect(jsonPath("$.limit").value(4718592))
                    .andExpect(jsonPath("$.actual").value(4718593));
        }

        @Test
        void presign은_fileSize가_없으면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-presign-nosize");

            // when & then
            mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"doc.pdf\",\"contentType\":\"application/pdf\"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void presign은_fileSize가_0이면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-presign-zerosize");

            // when & then
            mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"doc.pdf\",\"contentType\":\"application/pdf\",\"fileSize\":0}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void presign은_fileSize가_정확히_한도면_201을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-presign-boundary");

            // when & then
            mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"doc.pdf\",\"contentType\":\"application/pdf\",\"fileSize\":4718592}"))
                    .andExpect(status().isCreated());
        }

        @Test
        void complete는_실제_크기가_한도를_넘으면_400과_에러_코드_기준값_초과값을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-complete-oversize");
            String contentId = JsonPath.read(presign(accessToken, "doc.pdf", "application/pdf"), "$.contentId");
            fakeIssuer.uploadedSize = 4_718_593L;

            // when & then
            mockMvc.perform(post("/api/content/files/" + contentId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"doc.pdf\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("SOURCE_SIZE_EXCEEDED"))
                    .andExpect(jsonPath("$.limit").value(4718592))
                    .andExpect(jsonPath("$.actual").value(4718593));
        }

        @Test
        void complete는_업로드된_객체가_있으면_201과_콘텐츠_토큰_비례_크레딧을_반환한다() throws Exception {
            // given — S3 에 실제 PDF 가 올라와 있다(업로드 때 토큰 측정이 이 객체를 읽는다)
            String accessToken = login("sub-complete");
            String contentId = JsonPath.read(presign(accessToken, "doc.pdf", "application/pdf"), "$.contentId");
            uploadedObject(pdfBytes());

            // when & then
            mockMvc.perform(post("/api/content/files/" + contentId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"doc.pdf\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.fileId").value(contentId))
                    .andExpect(jsonPath("$.name").value("doc.pdf"))
                    .andExpect(jsonPath("$.fileType").value("PDF"))
                    .andExpect(jsonPath("$.url").isNotEmpty())
                    .andExpect(jsonPath("$.credits").value(1));
            // 생성 요청이 과금에 쓰는 토큰이 저장돼 있다
            assertThat(contentRepository.findById(contentId).orElseThrow().getLlmInputTokens()).isPositive();
        }

        @Test
        void complete는_읽을_수_없는_파일이면_400과_SOURCE_PARSE_FAILED_파일_정보를_반환한다() throws Exception {
            // given — 토큰 계산기(local)가 strict UTF-8로 해석하는 텍스트 문서에 잘못된 바이트를 심는다
            String accessToken = login("sub-complete-parse");
            String contentId = JsonPath.read(presign(accessToken, "깨진.md", "text/markdown"), "$.contentId");
            uploadedObject(new byte[]{(byte) 0xFF, (byte) 0xFE, (byte) 0xC3, 0x28});

            // when & then
            mockMvc.perform(post("/api/content/files/" + contentId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"깨진.md\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("SOURCE_PARSE_FAILED"))
                    .andExpect(jsonPath("$.fileId").value(contentId))
                    .andExpect(jsonPath("$.fileName").value("깨진.md"));
        }

        // presign 키에 클라이언트가 올린 객체 — complete 가 headObject 로 확인하고 측정이 URL 로 읽는다
        private void uploadedObject(byte[] bytes) {
            contentReader.register("https://test-bucket.s3.us-east-1.amazonaws.com/" + fakeIssuer.lastKey, bytes);
        }

        private static byte[] pdfBytes() throws java.io.IOException {
            try (org.apache.pdfbox.pdmodel.PDDocument document = PdfFixtures.documentWithPages("one", "two");
                 java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                document.save(out);
                return out.toByteArray();
            }
        }

        @Test
        void complete는_업로드된_객체가_없으면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-complete-missing");
            String contentId = JsonPath.read(presign(accessToken, "doc.pdf", "application/pdf"), "$.contentId");
            fakeIssuer.objectPresent = false;

            // when & then
            mockMvc.perform(post("/api/content/files/" + contentId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"doc.pdf\"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        // 변환이 LibreOffice 서브프로세스라 soffice 없는 로컬(macOS)에서는 스킵 — CI·배포 이미지에는 설치돼 있어 항상 돈다
        @EnabledIf("kr.moondeuk.api.content.infrastructure.office.OfficePdfRendererTest#sofficeAvailable")
        void complete는_pptx를_렌더링_PDF로_저장하고_fileType_PDF와_pdf_URL을_반환한다() throws Exception {
            // given: presign 키에 실제 pptx 바이트를 올려 둔다(실 렌더러 경유)
            String accessToken = login("sub-complete-pptx");
            String contentId = JsonPath.read(presign(accessToken, "강의.pptx",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation"), "$.contentId");
            fakeReader.register(fakeIssuer.lastKey, pptxWithSlides("첫 장", "둘째 장"));

            // when & then
            mockMvc.perform(post("/api/content/files/" + contentId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"강의.pptx\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.fileId").value(contentId))
                    .andExpect(jsonPath("$.name").value("강의.pptx"))
                    .andExpect(jsonPath("$.fileType").value("PDF"))
                    .andExpect(jsonPath("$.url", org.hamcrest.Matchers.endsWith(".pdf")));
            assertThat(fakeWriter.binaryObjects.keySet()).anyMatch(k -> k.endsWith("-강의.pdf"));
            assertThat(fakeIssuer.deletedKeys).isEmpty();
        }

        @Test
        void complete는_읽을_수_없는_pptx면_400과_SOURCE_CONVERSION_FAILED_파일명을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-complete-pptx-bad");
            String contentId = JsonPath.read(presign(accessToken, "깨진.pptx", "application/octet-stream"), "$.contentId");
            fakeReader.register(fakeIssuer.lastKey, new byte[]{1, 2, 3});

            // when & then — 파생물·DB 기록 없음, 원본 유지
            mockMvc.perform(post("/api/content/files/" + contentId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"깨진.pptx\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("SOURCE_CONVERSION_FAILED"))
                    .andExpect(jsonPath("$.fileName").value("깨진.pptx"));
            assertThat(fakeWriter.binaryObjects).isEmpty();
            assertThat(fakeIssuer.deletedKeys).isEmpty();
        }

        private static byte[] pptxWithSlides(String... texts) throws java.io.IOException {
            try (XMLSlideShow show = new XMLSlideShow()) {
                for (String text : texts) {
                    XSLFTextBox box = show.createSlide().createTextBox();
                    box.setAnchor(new java.awt.Rectangle(40, 40, 640, 200));
                    box.setText(text);
                }
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                show.write(out);
                return out.toByteArray();
            }
        }

        private String presign(String accessToken, String fileName, String contentType) throws Exception {
            return mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"" + fileName + "\",\"contentType\":\"" + contentType + "\",\"fileSize\":1024}"))
                    .andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString();
        }
    }
}
