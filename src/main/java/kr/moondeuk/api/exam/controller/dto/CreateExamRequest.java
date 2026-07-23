package kr.moondeuk.api.exam.controller.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record CreateExamRequest(
        @Schema(description = "출제 대상 폴더 ID 목록(1개 이상)", requiredMode = Schema.RequiredMode.REQUIRED)
        List<String> folderIds) {}
