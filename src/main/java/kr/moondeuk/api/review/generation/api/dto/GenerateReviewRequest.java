package kr.moondeuk.api.review.generation.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "퀴즈 생성 요청 — 파일들을 폴더 단위로 묶어 생성한다")
public record GenerateReviewRequest(
        @Schema(description = "생성할 폴더 목록(폴더당 잡 1개)", requiredMode = Schema.RequiredMode.REQUIRED)
        List<FolderRequest> folders) {

    public record FolderRequest(
            @Schema(description = "폴더 이름 — 생략하면 자동 명명(파일 1개: 콘텐츠명, N개: \"{첫 콘텐츠명} 외 N-1개\")")
            String name,
            @Schema(description = "폴더로 묶을 파일(콘텐츠) ID 목록", requiredMode = Schema.RequiredMode.REQUIRED)
            List<String> fileIds,
            @Schema(description = "업로드 출처 계측용(DEV-571) — 촬영·앨범 이미지를 스캔 PDF로 올린 경우 \"image\". "
                    + "생략하면 일반 파일로 간주. 노션 경로는 서버가 판정하므로 보낼 필요 없음.",
                    allowableValues = {"image", "file"})
            String sourceType) {
    }
}
