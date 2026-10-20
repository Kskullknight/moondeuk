package kr.moondeuk.api.content.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.content.application.dto.UploadedContent;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;

public record ContentResponse(
        @Schema(description = "저장된 콘텐츠(파일) ID — 복습 생성에 사용")
        String fileId,
        @Schema(description = "콘텐츠 이름(노션 페이지 제목 또는 원본 파일명)")
        String name,
        @Schema(description = "파일 형식")
        FileType fileType,
        @Schema(description = "S3 저장 URL")
        String url,
        @Schema(description = "이 파일로 퀴즈를 만들 때 차감되는 크레딧 — 업로드 때 잰 LLM 입력 토큰 ⌈토큰÷1만⌉(최소 1). "
                + "생성 요청은 같은 값으로 차감한다(프리미엄은 무차감)")
        int credits) {

    public static ContentResponse from(UploadedContent uploaded) {
        Content content = uploaded.content();
        return new ContentResponse(content.getId(), content.getName(),
                content.getFileType(), content.getUrl(), uploaded.credits());
    }
}
