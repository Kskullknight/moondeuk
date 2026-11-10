package kr.moondeuk.api.league.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

public record CreateLeagueRequest(
        @Schema(description = "리그 제목", example = "10월 셋째 주 리그") @NotBlank @Size(max = 200) String title,
        @Schema(description = "운영 계정 퀴즈 폴더 ID") @NotBlank String folderId,
        @Schema(description = "시작일(KST). 그날 00:00 에 전체 문제가 열린다", example = "2026-10-27") @NotNull LocalDate startDate,
        @Schema(description = "종료일(KST, 포함). 다음 날 00:00 에 종료", example = "2026-10-31") @NotNull LocalDate endDate) {
}
