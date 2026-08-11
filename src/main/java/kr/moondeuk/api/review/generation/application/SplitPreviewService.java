package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.FileSplitterFactory;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

// 청킹 결과를 미리 보여주는 조회 전용 서비스 — 품질 확인 용도라 아무것도 저장하지 않는다.
@Service
@RequiredArgsConstructor
public class SplitPreviewService {

    private final ContentRepository contentRepository;
    private final FileSplitterFactory fileSplitterFactory;

    public List<Chunk> preview(String memberId, String fileId) {
        if (fileId == null || fileId.isBlank()) {
            throw new IllegalArgumentException("fileId는 필수입니다");
        }
        Content content = contentRepository.findById(fileId)
                .orElseThrow(() -> new ContentNotFoundException(fileId));
        if (!content.isOwnedBy(memberId)) {
            throw new ContentAccessDeniedException();
        }
        if (content.getFileType() != FileType.MD) {
            throw new IllegalArgumentException("분할 미리보기는 마크다운 파일만 지원합니다: " + content.getFileType());
        }
        return fileSplitterFactory.create(content.getFileType()).splitFile(content);
    }
}
