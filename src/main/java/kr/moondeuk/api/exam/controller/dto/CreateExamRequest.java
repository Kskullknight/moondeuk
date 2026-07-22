package kr.moondeuk.api.exam.controller.dto;

import java.util.List;

public record CreateExamRequest(List<String> folderIds) {}
