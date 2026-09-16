package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentFormat;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentSource;
import software.amazon.awssdk.services.bedrockruntime.model.ImageBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ImageFormat;
import software.amazon.awssdk.services.bedrockruntime.model.ImageSource;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.S3Location;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolInputSchema;
import software.amazon.awssdk.services.bedrockruntime.model.ToolSpecification;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;
import software.amazon.awssdk.services.bedrockruntime.model.VideoBlock;
import software.amazon.awssdk.services.bedrockruntime.model.VideoFormat;
import software.amazon.awssdk.services.bedrockruntime.model.VideoSource;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.infrastructure.office.OfficeTextExtractor;
import kr.moondeuk.api.review.generation.exception.TokenCountException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class JtokkitConverseTokenCounterTest {

    private static final String MODEL_ID = "us.anthropic.claude-sonnet-4-6";
    // 기대값 산출용 — adapter와 같은 토크나이저를 쓰되, 테스트가 검증하는 것은 "요청 구조를 빠짐없이 합산하는가"다.
    private static final Encoding CL100K = Encodings.newDefaultEncodingRegistry()
            .getEncoding(EncodingType.CL100K_BASE);

    private final JtokkitConverseTokenCounter counter = new JtokkitConverseTokenCounter();

    private static int tokens(String text) {
        return CL100K.countTokensOrdinary(text);
    }

    private static Message userMessage(String text) {
        return Message.builder()
                .role(ConversationRole.USER)
                .content(ContentBlock.fromText(text))
                .build();
    }

    @Nested
    class 인자_검증 {

        @Test
        void 모델_ID가_없으면_거부한다() {
            // given
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(userMessage("hello")).build();

            // when & then
            assertThatIllegalArgumentException().isThrownBy(() -> counter.count(" ", request));
            assertThatIllegalArgumentException().isThrownBy(() -> counter.count(null, request));
        }

        @Test
        void 입력이_null이면_거부한다() {
            // when & then
            assertThatIllegalArgumentException().isThrownBy(() -> counter.count(MODEL_ID, null));
        }
    }

    @Nested
    class 텍스트_합산 {

        @Test
        void ASCII_텍스트_메시지의_토큰을_role과_함께_합산한다() {
            // given
            String text = "Generate a quiz from this document.";
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(userMessage(text))
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            assertThat(result.textTokens()).isEqualTo(tokens("user") + tokens(text));
            assertThat(result.imageTokens()).isZero();
        }

        @Test
        void 한글_텍스트도_합산한다() {
            // given
            String text = "이 문서로 복습 퀴즈를 만들어줘.";
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(userMessage(text))
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            assertThat(result.textTokens()).isEqualTo(tokens("user") + tokens(text));
        }

        @Test
        void 특수_토큰_문자열은_평문으로_취급한다() {
            // given - encodeOrdinary 계열이 아니면 <|endoftext|>에서 예외가 난다
            String text = "before <|endoftext|> after";
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(userMessage(text))
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            assertThat(result.textTokens()).isEqualTo(tokens("user") + tokens(text));
        }

        @Test
        void system_블록과_여러_메시지의_텍스트를_모두_합산한다() {
            // given
            String system1 = "너는 퀴즈 출제자다.";
            String system2 = "JSON으로만 답하라.";
            String userText = "1장을 요약해줘.";
            String assistantText = "1장의 핵심은 다음과 같습니다.";
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .system(SystemContentBlock.fromText(system1), SystemContentBlock.fromText(system2))
                    .messages(
                            userMessage(userText),
                            Message.builder()
                                    .role(ConversationRole.ASSISTANT)
                                    .content(ContentBlock.fromText(assistantText))
                                    .build())
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            int expected = tokens(system1) + tokens(system2)
                    + tokens("user") + tokens(userText)
                    + tokens("assistant") + tokens(assistantText);
            assertThat(result.textTokens()).isEqualTo(expected);
        }

        @Test
        void 한_메시지의_여러_텍스트_블록을_모두_합산한다() {
            // given
            String first = "첫 번째 지시.";
            String second = "두 번째 지시.";
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(ContentBlock.fromText(first), ContentBlock.fromText(second))
                            .build())
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            assertThat(result.textTokens()).isEqualTo(tokens("user") + tokens(first) + tokens(second));
        }

        @Test
        void 빈_요청은_0을_반환한다() {
            // given
            ConverseTokensRequest request = ConverseTokensRequest.builder().build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            assertThat(result.textTokens()).isZero();
        }
    }

    @Nested
    class 추가_요청_필드_합산 {

        @Test
        void additionalModelRequestFields를_JSON으로_합산한다() {
            // given
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(userMessage("hi"))
                    .additionalModelRequestFields(Document.mapBuilder()
                            .putBoolean("thinking", true).build())
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            assertThat(result.textTokens()).isEqualTo(
                    tokens("user") + tokens("hi") + tokens("{\"thinking\":true}"));
        }

        @Test
        void 중첩_맵과_리스트_문자열_숫자를_모두_JSON으로_환산한다() {
            // given
            Document fields = Document.mapBuilder()
                    .putDocument("config", Document.mapBuilder()
                            .putString("mode", "fast")
                            .putNumber("budget", 512)
                            .build())
                    .putDocument("tags", Document.listBuilder()
                            .addString("a").addString("b").build())
                    .build();
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(userMessage("hi"))
                    .additionalModelRequestFields(fields)
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            String expectedJson = "{\"config\":{\"mode\":\"fast\",\"budget\":512},\"tags\":[\"a\",\"b\"]}";
            assertThat(result.textTokens()).isEqualTo(
                    tokens("user") + tokens("hi") + tokens(expectedJson));
        }
    }

    @Nested
    class 문서_합산 {

        private ConverseTokensRequest documentRequest(DocumentBlock document) {
            return ConverseTokensRequest.builder()
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(ContentBlock.fromDocument(document))
                            .build())
                    .build();
        }

        @Test
        void 마크다운_문서는_이름과_UTF8_본문을_합산한다() {
            // given
            String markdown = "# 제목\n\n한글 본문입니다.";
            DocumentBlock document = DocumentBlock.builder()
                    .format(DocumentFormat.MD)
                    .name("study-material")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(
                            markdown.getBytes(StandardCharsets.UTF_8))))
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, documentRequest(document));

            // then
            assertThat(result.textTokens()).isEqualTo(
                    tokens("user") + tokens("study-material") + tokens(markdown));
        }

        @Test
        void PDF는_페이지마다_모델_티어_상한_이미지_토큰을_항상_합산한다() {
            // given - Converse는 옵션과 무관하게 PDF 각 페이지를 텍스트+이미지로 처리한다
            // (2026-08-27 Sonnet 4.6 실측: 페이지당 ≈1,568). 서버 래스터 크기는 알 수 없으므로
            // 표준 티어 이미지당 최대 비전 토큰 1,568을 페이지당 보수 추정치로 쓴다 — Letter 2쪽 = 3136
            byte[] pdf = TokenCountFixtures.pdfWithPages("page one", "page two");
            DocumentBlock document = DocumentBlock.builder()
                    .format(DocumentFormat.PDF)
                    .name("lecture")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(pdf)))
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, documentRequest(document));

            // then
            assertThat(result.textTokens()).isEqualTo(
                    tokens("user") + tokens("lecture") + tokens(extractText(pdf)));
            assertThat(result.imageTokens()).isEqualTo(3136);
        }

        @Test
        void 고해상_티어_모델은_PDF_페이지당_4784_토큰으로_추정한다() {
            // given - Claude 4.7 이후는 고해상 티어(이미지당 최대 4,784 비전 토큰)
            byte[] pdf = TokenCountFixtures.pdfWithPages("page one");
            DocumentBlock document = DocumentBlock.builder()
                    .format(DocumentFormat.PDF)
                    .name("lecture")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(pdf)))
                    .build();

            // when
            TokenCountResult result = counter.count("us.anthropic.claude-opus-4-7", documentRequest(document));

            // then
            assertThat(result.imageTokens()).isEqualTo(4784);
        }

        @Test
        void PDF_문서는_추출한_텍스트를_합산한다() {
            // given
            byte[] pdf = TokenCountFixtures.pdfWithPages("Hello world", "Second page");
            DocumentBlock document = DocumentBlock.builder()
                    .format(DocumentFormat.PDF)
                    .name("lecture")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(pdf)))
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, documentRequest(document));

            // then
            assertThat(result.textTokens()).isEqualTo(
                    tokens("user") + tokens("lecture") + tokens(extractText(pdf)));
        }

        @Test
        void 소유자_비밀번호만_걸린_PDF는_일반_PDF와_같이_계산한다() {
            // given - 사용자 비밀번호가 비어 있으면 뷰어·Bedrock 모두 그냥 연다(2026-09-10 Converse 실측).
            // 같은 본문의 비암호화 PDF와 텍스트·페이지 이미지 토큰이 같아야 한다.
            byte[] plain = TokenCountFixtures.pdfWithPages("page one", "page two");
            byte[] ownerOnly = TokenCountFixtures.ownerPasswordPdfWithPages("page one", "page two");

            // when
            TokenCountResult plainResult = counter.count(MODEL_ID, documentRequest(pdfDocument(plain)));
            TokenCountResult ownerOnlyResult = counter.count(MODEL_ID, documentRequest(pdfDocument(ownerOnly)));

            // then
            assertThat(ownerOnlyResult.textTokens()).isEqualTo(plainResult.textTokens());
            assertThat(ownerOnlyResult.imageTokens()).isEqualTo(plainResult.imageTokens()).isEqualTo(3136);
        }

        private DocumentBlock pdfDocument(byte[] pdf) {
            return DocumentBlock.builder()
                    .format(DocumentFormat.PDF)
                    .name("lecture")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(pdf)))
                    .build();
        }

        @Test
        void TXT_문서는_이름과_UTF8_본문을_합산한다() {
            // given
            String text = "plain text\n한글 메모";
            DocumentBlock document = DocumentBlock.builder()
                    .format(DocumentFormat.TXT)
                    .name("memo")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(text.getBytes(StandardCharsets.UTF_8))))
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, documentRequest(document));

            // then
            assertThat(result.textTokens()).isEqualTo(tokens("user") + tokens("memo") + tokens(text));
            assertThat(result.imageTokens()).isZero();
        }

        @Test
        void DOCX_문서는_추출한_문단_텍스트를_합산한다() {
            // given
            byte[] docx = TokenCountFixtures.docxWithParagraphs("첫 문단", "second paragraph");
            DocumentBlock document = DocumentBlock.builder()
                    .format(DocumentFormat.DOCX)
                    .name("report")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(docx)))
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, documentRequest(document));

            // then
            assertThat(result.textTokens()).isEqualTo(
                    tokens("user") + tokens("report") + tokens("첫 문단\nsecond paragraph\n"));
            assertThat(result.imageTokens()).isZero();
        }

        @Test
        void DOC_문서는_추출한_텍스트를_합산한다() {
            // given
            byte[] doc = TokenCountFixtures.sampleDoc();
            DocumentBlock document = DocumentBlock.builder()
                    .format(DocumentFormat.DOC)
                    .name("legacy")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(doc)))
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, documentRequest(document));

            // then: 기대값은 같은 추출기로 뽑은 텍스트 — 검증 대상은 "추출 텍스트를 빠짐없이 합산하는가"다
            String extracted = new OfficeTextExtractor().extract(FileType.DOC, doc);
            assertThat(extracted).contains("Word 97 fixture");
            assertThat(result.textTokens()).isEqualTo(tokens("user") + tokens("legacy") + tokens(extracted));
            assertThat(result.imageTokens()).isZero();
        }

        private String extractText(byte[] pdf) {
            try (PDDocument document = Loader.loadPDF(pdf)) {
                return new PDFTextStripper().getText(document);
            } catch (IOException e) {
                throw new UncheckedIOException("기대값용 PDF 텍스트 추출 실패", e);
            }
        }
    }

    @Nested
    class 이미지_합산 {

        private ConverseTokensRequest imageRequest(int width, int height) {
            return ConverseTokensRequest.builder()
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(ContentBlock.fromImage(ImageBlock.builder()
                                    .format(ImageFormat.PNG)
                                    .source(ImageSource.fromBytes(SdkBytes.fromByteArray(
                                            TokenCountFixtures.pngBytes(width, height))))
                                    .build()))
                            .build())
                    .build();
        }

        @Test
        void 이미지는_28px_패치_수로_이미지_토큰을_계산한다() {
            // when
            TokenCountResult result = counter.count(MODEL_ID, imageRequest(200, 100));

            // then - ⌈200/28⌉ × ⌈100/28⌉ = 8 × 4 = 32, role은 텍스트 토큰으로 구분된다
            assertThat(result.imageTokens()).isEqualTo(32);
            assertThat(result.textTokens()).isEqualTo(tokens("user"));
        }

        @Test
        void 패치_경계에_걸치는_치수는_올림한다() {
            // when & then - 30×25 → ⌈30/28⌉ × ⌈25/28⌉ = 2 × 1 = 2
            assertThat(counter.count(MODEL_ID, imageRequest(30, 25)).imageTokens()).isEqualTo(2);
        }

        @Test
        void 최소_크기_이미지도_1토큰_이상으로_계산한다() {
            // when & then - 1×1 → 1 × 1 = 1
            assertThat(counter.count(MODEL_ID, imageRequest(1, 1)).imageTokens()).isEqualTo(1);
        }

        @Test
        void 문서_표의_기준값과_일치한다() {
            // when & then - vision 문서 "Resolution and token cost" 표(표준 티어)
            assertThat(counter.count(MODEL_ID, imageRequest(200, 200)).imageTokens()).isEqualTo(64);
            assertThat(counter.count(MODEL_ID, imageRequest(1000, 1000)).imageTokens()).isEqualTo(1296);
        }

        @Test
        void 티어_상한을_넘는_이미지는_비율을_유지해_축소한_크기로_계산한다() {
            // when & then - 1920×1080: 표준 티어는 1456×819로 축소 → 52 × 30 = 1560,
            // 고해상 티어(Claude 4.7+)는 축소 없이 69 × 39 = 2691 (문서 표 값)
            assertThat(counter.count(MODEL_ID, imageRequest(1920, 1080)).imageTokens()).isEqualTo(1560);
            assertThat(counter.count("us.anthropic.claude-opus-4-7", imageRequest(1920, 1080)).imageTokens())
                    .isEqualTo(2691);
        }
    }

    @Nested
    class 혼합_합산 {

        @Test
        void 문서와_이미지와_텍스트가_섞인_요청을_모두_합산한다() {
            // given - 실제 퀴즈 생성 요청 형태: system + (document → image → text) 순 USER 메시지
            String system = "너는 퀴즈 출제자다.";
            String markdown = "# 정리 노트\n\n내용";
            String instruction = "퀴즈 5개를 만들어줘.";
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .system(SystemContentBlock.fromText(system))
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(
                                    ContentBlock.fromDocument(DocumentBlock.builder()
                                            .format(DocumentFormat.MD)
                                            .name("study-material")
                                            .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(
                                                    markdown.getBytes(StandardCharsets.UTF_8))))
                                            .build()),
                                    ContentBlock.fromImage(ImageBlock.builder()
                                            .format(ImageFormat.PNG)
                                            .source(ImageSource.fromBytes(SdkBytes.fromByteArray(
                                                    TokenCountFixtures.pngBytes(150, 100))))
                                            .build()),
                                    ContentBlock.fromText(instruction))
                            .build())
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then - 150×100 → ⌈150/28⌉ × ⌈100/28⌉ = 6 × 4 = 24는 이미지 토큰으로, 나머지는 텍스트 토큰으로 구분된다
            int expectedText = tokens(system) + tokens("user")
                    + tokens("study-material") + tokens(markdown)
                    + tokens(instruction);
            assertThat(result.textTokens()).isEqualTo(expectedText);
            assertThat(result.imageTokens()).isEqualTo(24);
        }
    }

    @Nested
    class 실패_계약 {

        private ConverseTokensRequest requestOf(ContentBlock block) {
            return ConverseTokensRequest.builder()
                    .messages(Message.builder().role(ConversationRole.USER).content(block).build())
                    .build();
        }

        private void assertFailure(ConverseTokensRequest request, TokenCountException.FailureType expected) {
            org.assertj.core.api.Assertions.assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, request))
                    .satisfies(e -> assertThat(e.failureType()).isEqualTo(expected));
        }

        @Test
        void S3_참조_문서는_미지원으로_거부한다() {
            // given - 계약: 호출자가 미리 내려받아 인라인 bytes로 전달해야 한다
            ContentBlock block = ContentBlock.fromDocument(DocumentBlock.builder()
                    .format(DocumentFormat.PDF)
                    .name("remote")
                    .source(DocumentSource.fromS3Location(S3Location.builder()
                            .uri("s3://bucket/key.pdf").build()))
                    .build());

            // when & then
            assertFailure(requestOf(block), TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT);
        }

        @Test
        void S3_참조_이미지는_미지원으로_거부한다() {
            // given
            ContentBlock block = ContentBlock.fromImage(ImageBlock.builder()
                    .format(ImageFormat.PNG)
                    .source(ImageSource.fromS3Location(S3Location.builder()
                            .uri("s3://bucket/image.png").build()))
                    .build());

            // when & then
            assertFailure(requestOf(block), TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT);
        }

        @Test
        void 손상된_DOCX는_미디어_해석_실패로_거부한다() {
            // given: 업로드 가능한 오피스 형식(DOCX)이지만 내용이 docx가 아니다
            ContentBlock block = ContentBlock.fromDocument(DocumentBlock.builder()
                    .format(DocumentFormat.DOCX)
                    .name("doc")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(new byte[]{1, 2, 3})))
                    .build());

            // when & then
            assertFailure(requestOf(block), TokenCountException.FailureType.INVALID_MEDIA);
        }

        @Test
        void 업로드_불가_오피스_포맷은_미지원으로_거부한다() {
            // given: XLSX는 FileType에 없다 — 과소계산 대신 명시적으로 거부한다
            ContentBlock block = ContentBlock.fromDocument(DocumentBlock.builder()
                    .format(DocumentFormat.XLSX)
                    .name("sheet")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(new byte[]{1, 2, 3})))
                    .build());

            // when & then
            assertFailure(requestOf(block), TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT);
        }

        @Test
        void 비디오_블록은_미지원으로_거부한다() {
            // given
            ContentBlock block = ContentBlock.fromVideo(VideoBlock.builder()
                    .format(VideoFormat.MP4)
                    .source(VideoSource.builder()
                            .bytes(SdkBytes.fromByteArray(new byte[]{1, 2, 3})).build())
                    .build());

            // when & then
            assertFailure(requestOf(block), TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT);
        }

        @Test
        void toolUse_블록은_미지원으로_거부한다() {
            // given - 이 프로젝트는 tool을 쓰지 않으므로 계산 대신 명시적으로 거부한다
            ContentBlock block = ContentBlock.fromToolUse(ToolUseBlock.builder()
                    .toolUseId("tooluse-1")
                    .name("get_weather")
                    .input(Document.fromString("{}"))
                    .build());

            // when & then
            assertFailure(requestOf(block), TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT);
        }

        @Test
        void toolConfig가_있으면_미지원으로_거부한다() {
            // given
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(userMessage("hi"))
                    .toolConfig(t -> t.tools(software.amazon.awssdk.services.bedrockruntime.model.Tool
                            .fromToolSpec(ToolSpecification.builder()
                                    .name("noop")
                                    .inputSchema(ToolInputSchema.fromJson(
                                            Document.mapBuilder().putString("type", "object").build()))
                                    .build())))
                    .build();

            // when & then
            assertFailure(request, TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT);
        }

        @Test
        void 손상된_PDF는_미디어_오류로_거부한다() {
            // given
            ContentBlock block = ContentBlock.fromDocument(DocumentBlock.builder()
                    .format(DocumentFormat.PDF)
                    .name("broken")
                    .source(DocumentSource.fromBytes(SdkBytes.fromUtf8String("PDF 아님")))
                    .build());

            // when & then
            assertFailure(requestOf(block), TokenCountException.FailureType.INVALID_MEDIA);
        }

        @Test
        void 사용자_비밀번호_PDF는_미디어_오류로_거부한다() {
            // given - 비밀번호 없이 열리지 않는 PDF는 Bedrock도 거부한다(password protected).
            ContentBlock block = ContentBlock.fromDocument(DocumentBlock.builder()
                    .format(DocumentFormat.PDF)
                    .name("locked")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(
                            TokenCountFixtures.userPasswordPdfWithPages("secret page"))))
                    .build());

            // when & then
            org.assertj.core.api.Assertions.assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, requestOf(block)))
                    .satisfies(e -> {
                        assertThat(e.failureType()).isEqualTo(TokenCountException.FailureType.INVALID_MEDIA);
                        assertThat(e.getMessage()).contains("비밀번호");
                    });
        }

        @Test
        void 손상된_이미지는_미디어_오류로_거부한다() {
            // given
            ContentBlock block = ContentBlock.fromImage(ImageBlock.builder()
                    .format(ImageFormat.PNG)
                    .source(ImageSource.fromBytes(SdkBytes.fromByteArray(new byte[]{9, 9, 9, 9})))
                    .build());

            // when & then
            assertFailure(requestOf(block), TokenCountException.FailureType.INVALID_MEDIA);
        }

        @Test
        void 잘못된_UTF8_텍스트_문서는_미디어_오류로_거부한다() {
            // given - 0xFF는 UTF-8에서 유효하지 않은 바이트다
            ContentBlock block = ContentBlock.fromDocument(DocumentBlock.builder()
                    .format(DocumentFormat.MD)
                    .name("bad-encoding")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(
                            new byte[]{(byte) 0xFF, (byte) 0xFE, 0x41})))
                    .build());

            // when & then
            assertFailure(requestOf(block), TokenCountException.FailureType.INVALID_MEDIA);
        }
    }
}
