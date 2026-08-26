package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.content.repository.NotionImageRepository;
import kr.moondeuk.api.review.generation.application.dto.TokenCountPreview;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.token.ConverseTokenCounter;
import kr.moondeuk.api.review.generation.infrastructure.ai.token.TokenCountResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.SdkBytes;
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

import java.util.ArrayList;
import java.util.List;

// 업로드 파일(MD·PDF)을 퀴즈 생성과 같은 document 블록으로 조립해 입력 토큰을 미리 계산하는
// 조회 전용 서비스 — 품질·예산 확인 용도라 아무것도 저장하지 않는다 (DEV-438).
@Service
public class TokenCountPreviewService {

    private final ContentRepository contentRepository;
    private final S3ContentReader contentReader;
    private final ConverseTokenCounter tokenCounter;
    private final NotionImageRepository notionImageRepository;
    private final ImageDeliveryLimits imageDeliveryLimits;
    private final String defaultModelId;

    // s3ContentReader 파라미터 이름은 빈 이름과 일치해야 한다 — S3ContentReader 구현 빈이 2개
    // (publicS3ContentReader·s3ContentReader)라 이름 매칭으로 모호성을 해소한다(기존 서비스와 동일).
    public TokenCountPreviewService(ContentRepository contentRepository,
                                    S3ContentReader s3ContentReader,
                                    ConverseTokenCounter tokenCounter,
                                    NotionImageRepository notionImageRepository,
                                    ImageDeliveryLimits imageDeliveryLimits,
                                    @Value("${app.ai.bedrock.sdk.model-id}") String defaultModelId) {
        this.contentRepository = contentRepository;
        this.contentReader = s3ContentReader;
        this.tokenCounter = tokenCounter;
        this.notionImageRepository = notionImageRepository;
        this.imageDeliveryLimits = imageDeliveryLimits;
        this.defaultModelId = defaultModelId;
    }

    // enableCitations: PDF를 Claude 비주얼 모드(citations 활성) 기준으로 계산할지 —
    // 실제 퀴즈 생성 요청과 같은 값을 원하면 false(기본).
    public TokenCountPreview preview(String memberId, String fileId, String modelId, String userPrompt,
                                     boolean enableCitations) {
        if (fileId == null || fileId.isBlank()) {
            throw new IllegalArgumentException("fileId는 필수입니다");
        }
        Content content = contentRepository.findById(fileId)
                .orElseThrow(() -> new ContentNotFoundException(fileId));
        if (!content.isOwnedBy(memberId)) {
            throw new ContentAccessDeniedException();
        }
        byte[] documentBytes = contentReader.download(content.getUrl());

        // 퀴즈 생성 요청과 같은 블록 순서(문서 → 이미지들 → 지시문)로 조립한다 — 계산 대상이 실제 요청
        // 형태와 같도록. 본문 이미지 표식([이미지 N])은 생략한다 — 수 토큰 수준 근사.
        List<ContentBlock> blocks = new ArrayList<>();
        DocumentBlock.Builder documentBuilder = DocumentBlock.builder()
                .format(toDocumentFormat(content.getFileType()))
                .name("study-material")
                .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(documentBytes)));
        if (enableCitations) {
            documentBuilder.citations(c -> c.enabled(true));
        }
        blocks.add(ContentBlock.fromDocument(documentBuilder.build()));
        blocks.addAll(imageBlocks(content));
        if (userPrompt != null && !userPrompt.isBlank()) {
            blocks.add(ContentBlock.fromText(userPrompt));
        }
        ConverseTokensRequest request = ConverseTokensRequest.builder()
                .messages(Message.builder().role(ConversationRole.USER).content(blocks).build())
                .build();

        String effectiveModelId = (modelId == null || modelId.isBlank()) ? defaultModelId : modelId;
        TokenCountResult result = tokenCounter.count(effectiveModelId, request);
        return new TokenCountPreview(effectiveModelId, result.textTokens(), result.imageTokens());
    }

    // 퀴즈 생성(doGenerate)과 같은 규칙: 노션 유래 콘텐츠의 이관 이미지를 등장 순서대로,
    // 첨부 가능(OTHER 제외) 형식만, 상한(maxCount)까지 image 블록으로 붙인다.
    private List<ContentBlock> imageBlocks(Content content) {
        if (!content.isFromNotion()) {
            return List.of();
        }
        return notionImageRepository.findAllByFileIdOrderByImageOrderAsc(content.getId()).stream()
                .filter(image -> image.getImageType().isAttachable())
                .limit(imageDeliveryLimits.maxCount())
                .map(image -> ContentBlock.fromImage(ImageBlock.builder()
                        .format(toImageFormat(image.getImageType()))
                        .source(ImageSource.fromBytes(SdkBytes.fromByteArray(
                                contentReader.download(image.getUrl()))))
                        .build()))
                .toList();
    }

    private DocumentFormat toDocumentFormat(FileType fileType) {
        return switch (fileType) {
            case MD -> DocumentFormat.MD;
            case PDF -> DocumentFormat.PDF;
        };
    }

    // SdkBedrockLlmClient와 동일한 매핑 — OTHER는 isAttachable 필터에서 이미 걸러진다.
    private static ImageFormat toImageFormat(kr.moondeuk.api.content.domain.ImageType type) {
        return switch (type) {
            case PNG -> ImageFormat.PNG;
            case JPEG -> ImageFormat.JPEG;
            case GIF -> ImageFormat.GIF;
            case WEBP -> ImageFormat.WEBP;
            case OTHER -> throw new IllegalArgumentException("첨부 불가 형식: " + type);
        };
    }
}
