package kr.moondeuk.api.review.generation.api.dto;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;

import java.util.List;

public record SplitPreviewResponse(List<ChunkView> chunks) {

    public record ChunkView(String text) {
    }

    public static SplitPreviewResponse from(List<Chunk> chunks) {
        List<ChunkView> views = chunks.stream()
                .map(chunk -> new ChunkView(chunk.getText()))
                .toList();
        return new SplitPreviewResponse(views);
    }
}
