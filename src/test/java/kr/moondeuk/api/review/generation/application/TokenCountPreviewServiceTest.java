package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.content.domain.NotionImage;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.content.repository.NotionImageRepository;
import kr.moondeuk.api.review.generation.application.dto.TokenCountPreview;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.token.ConverseTokenCounter;
import kr.moondeuk.api.review.generation.infrastructure.ai.token.TokenCountResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentFormat;
import software.amazon.awssdk.services.bedrockruntime.model.ImageFormat;
import software.amazon.awssdk.services.bedrockruntime.model.Message;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TokenCountPreviewServiceTest {

    private static final String MEMBER = "member-1";
    private static final String FILE = "file-1";
    private static final String URL = "https://bucket.s3.amazonaws.com/member/member-1/upload/doc.md";
    private static final String DEFAULT_MODEL = "default-model-id";
    private static final String SYSTEM = "너는 출제자다";
    private static final byte[] BYTES = "# 제목\n본문".getBytes(StandardCharsets.UTF_8);

    // 상한 절단 검증을 위해 이미지 최대 2장으로 둔다
    private static final ImageDeliveryLimits LIMITS = new ImageDeliveryLimits(8000, 3_932_160L, 2);

    private ContentRepository contentRepository;
    private S3ContentReader contentReader;
    private ConverseTokenCounter tokenCounter;
    private NotionImageRepository notionImageRepository;
    private QuizPromptProvider promptProvider;
    private TokenCountPreviewService service;
    private Content content;

    @BeforeEach
    void setUp() {
        contentRepository = mock(ContentRepository.class);
        contentReader = mock(S3ContentReader.class);
        tokenCounter = mock(ConverseTokenCounter.class);
        notionImageRepository = mock(NotionImageRepository.class);
        promptProvider = mock(QuizPromptProvider.class);
        when(promptProvider.systemPrompt()).thenReturn(SYSTEM);
        service = new TokenCountPreviewService(contentRepository, contentReader, tokenCounter,
                notionImageRepository, LIMITS, promptProvider, DEFAULT_MODEL);
        content = mock(Content.class);
        when(contentRepository.findById(FILE)).thenReturn(Optional.of(content));
        when(content.getId()).thenReturn(FILE);
        when(content.isOwnedBy(MEMBER)).thenReturn(true);
        when(content.getFileType()).thenReturn(FileType.MD);
        when(content.getUrl()).thenReturn(URL);
        when(contentReader.download(URL)).thenReturn(BYTES);
        when(tokenCounter.count(anyString(), any(ConverseTokensRequest.class)))
                .thenReturn(new TokenCountResult(40, 2));
    }

    private NotionImage notionImage(int order, String url, ImageType type) {
        return NotionImage.create("img-" + order, FILE, order, "key-" + order, url, type, 10L, false);
    }

    private ConverseTokensRequest capturedRequest() {
        ArgumentCaptor<ConverseTokensRequest> captor = ArgumentCaptor.forClass(ConverseTokensRequest.class);
        verify(tokenCounter).count(anyString(), captor.capture());
        return captor.getValue();
    }

    @Nested
    class 요청_조립 {

        @Test
        void 마크다운_파일을_document_블록으로_조립해_계산한다() {
            // when
            TokenCountPreview preview = service.preview(MEMBER, FILE, null, null);

            // then - counter의 텍스트/이미지 구분이 그대로 전달된다
            assertThat(preview.modelId()).isEqualTo(DEFAULT_MODEL);
            assertThat(preview.textTokens()).isEqualTo(40);
            assertThat(preview.imageTokens()).isEqualTo(2);
            assertThat(preview.totalTokens()).isEqualTo(42);
            ConverseTokensRequest request = capturedRequest();
            assertThat(request.messages()).hasSize(1);
            Message message = request.messages().getFirst();
            assertThat(message.role()).isEqualTo(ConversationRole.USER);
            List<ContentBlock> blocks = message.content();
            assertThat(blocks).hasSize(1);
            assertThat(blocks.getFirst().document().format()).isEqualTo(DocumentFormat.MD);
            assertThat(blocks.getFirst().document().name()).isEqualTo("study-material");
            assertThat(blocks.getFirst().document().source().bytes().asByteArray()).isEqualTo(BYTES);
        }

        @Test
        void PDF_파일은_PDF_포맷_document_블록으로_조립한다() {
            // given
            when(content.getFileType()).thenReturn(FileType.PDF);

            // when
            service.preview(MEMBER, FILE, null, null);

            // then
            assertThat(capturedRequest().messages().getFirst().content().getFirst().document().format())
                    .isEqualTo(DocumentFormat.PDF);
        }

        @Test
        void userPrompt가_있으면_문서_뒤에_텍스트_블록으로_붙인다() {
            // when
            service.preview(MEMBER, FILE, null, "퀴즈 5개 만들어줘");

            // then
            List<ContentBlock> blocks = capturedRequest().messages().get(0).content();
            assertThat(blocks).hasSize(2);
            assertThat(blocks.get(1).text()).isEqualTo("퀴즈 5개 만들어줘");
        }

        @Test
        void modelId를_지정하면_그_모델로_계산한다() {
            // when
            TokenCountPreview preview = service.preview(MEMBER, FILE, "other-model", null);

            // then
            assertThat(preview.modelId()).isEqualTo("other-model");
            verify(tokenCounter).count(org.mockito.ArgumentMatchers.eq("other-model"),
                    any(ConverseTokensRequest.class));
        }

        @Test
        void 빈_modelId는_기본_모델로_대체한다() {
            // when
            TokenCountPreview preview = service.preview(MEMBER, FILE, "  ", null);

            // then
            assertThat(preview.modelId()).isEqualTo(DEFAULT_MODEL);
        }

    }

    @Nested
    class 이미지_조립 {

        // 퀴즈 생성(doGenerate)과 같은 규칙: 노션 유래 콘텐츠의 이관 이미지를 등장 순서대로,
        // 첨부 가능(OTHER 제외) 형식만, 상한(maxCount)까지 image 블록으로 붙인다.
        @Test
        void 노션_콘텐츠는_첨부_가능_이미지를_순서대로_image_블록으로_붙인다() {
            // given
            when(content.isFromNotion()).thenReturn(true);
            when(notionImageRepository.findAllByFileIdOrderByImageOrderAsc(FILE)).thenReturn(List.of(
                    notionImage(0, "https://s3/img0", ImageType.PNG),
                    notionImage(1, "https://s3/img1", ImageType.OTHER),
                    notionImage(2, "https://s3/img2", ImageType.JPEG)));
            when(contentReader.download("https://s3/img0")).thenReturn(new byte[]{0});
            when(contentReader.download("https://s3/img2")).thenReturn(new byte[]{2});

            // when
            service.preview(MEMBER, FILE, null, "퀴즈 만들어줘");

            // then - 문서 → 이미지들 → 지시문 순서, OTHER는 제외
            List<ContentBlock> blocks = capturedRequest().messages().getFirst().content();
            assertThat(blocks).hasSize(4);
            assertThat(blocks.get(1).image().format())
                    .isEqualTo(software.amazon.awssdk.services.bedrockruntime.model.ImageFormat.PNG);
            assertThat(blocks.get(1).image().source().bytes().asByteArray()).isEqualTo(new byte[]{0});
            assertThat(blocks.get(2).image().format())
                    .isEqualTo(software.amazon.awssdk.services.bedrockruntime.model.ImageFormat.JPEG);
            assertThat(blocks.get(3).text()).isEqualTo("퀴즈 만들어줘");
        }

        @Test
        void 상한을_넘는_이미지는_앞에서부터만_첨부한다() {
            // given - maxCount 2, 첨부 가능 3장
            when(content.isFromNotion()).thenReturn(true);
            when(notionImageRepository.findAllByFileIdOrderByImageOrderAsc(FILE)).thenReturn(List.of(
                    notionImage(0, "https://s3/img0", ImageType.PNG),
                    notionImage(1, "https://s3/img1", ImageType.PNG),
                    notionImage(2, "https://s3/img2", ImageType.PNG)));
            when(contentReader.download("https://s3/img0")).thenReturn(new byte[]{0});
            when(contentReader.download("https://s3/img1")).thenReturn(new byte[]{1});

            // when
            service.preview(MEMBER, FILE, null, null);

            // then - 문서 + 이미지 2장
            List<ContentBlock> blocks = capturedRequest().messages().getFirst().content();
            assertThat(blocks).hasSize(3);
            assertThat(blocks.get(2).image().source().bytes().asByteArray()).isEqualTo(new byte[]{1});
        }

        @Test
        void 비노션_콘텐츠는_이미지를_조회하지_않는다() {
            // when
            service.preview(MEMBER, FILE, null, null);

            // then
            verifyNoInteractions(notionImageRepository);
        }
    }

    @Nested
    class 생성_입력_계산 {

        @Test
        void system_프롬프트와_문서를_함께_세고_지시문은_넣지_않는다() {
            // when
            TokenCountPreview preview = service.countGenerationInput(content);

            // then
            assertThat(preview.modelId()).isEqualTo(DEFAULT_MODEL);
            assertThat(preview.totalTokens()).isEqualTo(42);
            ConverseTokensRequest request = capturedRequest();
            assertThat(request.system()).hasSize(1);
            assertThat(request.system().getFirst().text()).isEqualTo(SYSTEM);
            List<ContentBlock> blocks = request.messages().getFirst().content();
            assertThat(blocks).hasSize(1);
            assertThat(blocks.getFirst().document().format()).isEqualTo(DocumentFormat.MD);
            assertThat(blocks).noneMatch(block -> block.text() != null);
        }

        @Test
        void 노션_유래면_첨부_가능_이미지를_문서_뒤에_붙인다() {
            // given
            when(content.isFromNotion()).thenReturn(true);
            when(notionImageRepository.findAllByFileIdOrderByImageOrderAsc(FILE))
                    .thenReturn(List.of(notionImage(0, "https://s3/img-0.png", ImageType.PNG),
                            notionImage(1, "https://s3/img-1.svg", ImageType.OTHER)));
            when(contentReader.download("https://s3/img-0.png")).thenReturn(new byte[]{1, 2, 3});

            // when
            service.countGenerationInput(content);

            // then — 문서 → 이미지(OTHER 제외) 순, 지시문 없음
            List<ContentBlock> blocks = capturedRequest().messages().getFirst().content();
            assertThat(blocks).hasSize(2);
            assertThat(blocks.get(0).document()).isNotNull();
            assertThat(blocks.get(1).image().format()).isEqualTo(ImageFormat.PNG);
        }

        @Test
        void 미리보기는_여전히_지시문을_마지막_블록으로_붙이고_system은_비운다() {
            // when
            service.preview(MEMBER, FILE, null, "문제 내줘");

            // then — 기존 계약 불변(회귀 방지)
            ConverseTokensRequest request = capturedRequest();
            assertThat(request.system()).isEmpty();
            List<ContentBlock> blocks = request.messages().getFirst().content();
            assertThat(blocks.getLast().text()).isEqualTo("문제 내줘");
        }
    }

    @Nested
    class 검증 {

        @Test
        void fileId가_없으면_거부한다() {
            // when & then
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> service.preview(MEMBER, " ", null, null));
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> service.preview(MEMBER, null, null, null));
            verifyNoInteractions(tokenCounter);
        }

        @Test
        void 파일이_없으면_ContentNotFound_예외를_던진다() {
            // given
            when(contentRepository.findById("missing")).thenReturn(Optional.empty());

            // when & then
            assertThatThrownBy(() -> service.preview(MEMBER, "missing", null, null))
                    .isInstanceOf(ContentNotFoundException.class);
        }

        @Test
        void 소유자가_아니면_접근_거부_예외를_던진다() {
            // given
            when(content.isOwnedBy(MEMBER)).thenReturn(false);

            // when & then
            assertThatThrownBy(() -> service.preview(MEMBER, FILE, null, null))
                    .isInstanceOf(ContentAccessDeniedException.class);
        }
    }
}
