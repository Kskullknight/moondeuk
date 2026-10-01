package kr.moondeuk.api.review.generation.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "퀴즈 생성 요청 — 파일들을 폴더 단위로 묶어 생성한다")
public record GenerateReviewRequest(
        @Schema(description = "생성할 폴더 목록(폴더당 잡 1개)", requiredMode = Schema.RequiredMode.REQUIRED)
        List<FolderRequest> folders) {

    public record FolderRequest(
            @Schema(description = "폴더 이름 — 생략하면 자동 명명(이미지: \"MM/dd 사진 문제집\", 파일 1개: 콘텐츠명, "
                    + "N개: \"{첫 콘텐츠명} 외 N-1개\"). 자동 명명 이미지 폴더는 생성 완료 시 내용 기반 AI 제목으로 바뀐다(DEV-567) — "
                    + "이름을 보내면 그 이름이 유지되고 AI 제목이 적용되지 않으니, 사용자가 직접 입력한 경우에만 보낼 것")
            String name,
            @Schema(description = "폴더로 묶을 파일(콘텐츠) ID 목록", requiredMode = Schema.RequiredMode.REQUIRED)
            List<String> fileIds,
            @Schema(description = "업로드 출처(DEV-571 계측 + DEV-567 명명) — 촬영·앨범 이미지를 스캔 PDF로 올린 경우 \"image\". "
                    + "image 이고 name 생략이면 서버가 \"MM/dd 사진 문제집\"(KST)으로 임시 명명한다. "
                    + "생략하면 일반 파일로 간주. 노션 경로는 서버가 판정하므로 보낼 필요 없음.",
                    allowableValues = {"image", "file"})
            String sourceType) {
    }
}
