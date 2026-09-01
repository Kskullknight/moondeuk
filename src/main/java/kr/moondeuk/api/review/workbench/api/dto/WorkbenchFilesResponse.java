package kr.moondeuk.api.review.workbench.api.dto;

import kr.moondeuk.api.content.domain.Content;

import java.util.List;

public record WorkbenchFilesResponse(List<FileItem> files) {

    public static WorkbenchFilesResponse from(List<Content> contents) {
        return new WorkbenchFilesResponse(contents.stream()
                .map(c -> new FileItem(c.getId(), c.getName(), c.getFileSize(),
                        c.getCreatedAt() == null ? null : c.getCreatedAt().toString()))
                .toList());
    }

    public record FileItem(String fileId, String name, long fileSize, String createdAt) {
    }
}
