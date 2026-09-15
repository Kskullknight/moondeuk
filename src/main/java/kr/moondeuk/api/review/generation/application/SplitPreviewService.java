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

    // minChars/maxChars/forceMergeChars는 병합 기준 실험용 오버라이드 — null이면 기본값을 쓴다
    // (검증은 병합 전략 생성자가 담당).
    public List<Chunk> preview(String memberId, String fileId,
                               Integer minChars, Integer maxChars, Integer forceMergeChars) {
        if (fileId == null || fileId.isBlank()) {
            throw new IllegalArgumentException("fileId는 필수입니다");
        }
        Content content = contentRepository.findById(fileId)
                .orElseThrow(() -> new ContentNotFoundException(fileId));
        if (!content.isOwnedBy(memberId)) {
            throw new ContentAccessDeniedException();
        }
        if (content.getFileType() != FileType.MD && content.getFileType() != FileType.TXT) {
            throw new IllegalArgumentException("분할 미리보기는 마크다운·txt 파일만 지원합니다: " + content.getFileType());
        }
        return fileSplitterFactory.create(content.getFileType(), minChars, maxChars, forceMergeChars)
                .splitFile(content);
    }

}
