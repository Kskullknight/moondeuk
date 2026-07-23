package kr.moondeuk.api.exam.controller.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record SubmitAnswerRequest(
        @Schema(description = "답안을 기록할 문항(퀴즈) ID", requiredMode = Schema.RequiredMode.REQUIRED)
        String quizId,
        @Schema(description = "선택한 보기 텍스트(choices 중 하나)", requiredMode = Schema.RequiredMode.REQUIRED)
        String selectedChoice) {}
