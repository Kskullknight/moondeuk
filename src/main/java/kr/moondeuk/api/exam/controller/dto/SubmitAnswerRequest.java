package kr.moondeuk.api.exam.controller.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record SubmitAnswerRequest(
        @Schema(description = "답안을 기록할 문항(퀴즈) ID", requiredMode = Schema.RequiredMode.REQUIRED)
        String quizId,
        @Schema(description = "선택한 보기 번호(choices 의 0-based 인덱스)", requiredMode = Schema.RequiredMode.REQUIRED)
        int selectedNumber) {}
