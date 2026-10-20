package kr.moondeuk.api.review.workbench.application.sentence;

import java.util.List;

import org.springframework.stereotype.Service;

import kr.moondeuk.api.review.generation.application.sentence.SentenceChunker;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunkOptions;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.PdfTranscriptionService;
import kr.moondeuk.api.review.generation.application.SplitPreviewService;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;

// 문장 청킹 미리보기(추적 탭) — 워크벤치 실행과 같은 원본 청크(md·txt 는 운영 분할기, pdf·ppt·pptx 는 운영 텍스트 변환)를 만든 뒤
// SentenceChunker 에 넘긴다. 생성·저장 없음. 텍스트 변환은 LLM 호출이라 느리지만 같은 파일·모델은 S3 캐시를 재사용한다.
@Service
public class SentenceSplitPreviewService {

    private final ContentRepository contentRepository;
    private final SplitPreviewService splitPreviewService;
    private final PdfTranscriptionService transcriptionService;
    private final SentenceChunker chunker;

    public SentenceSplitPreviewService(ContentRepository contentRepository, SplitPreviewService splitPreviewService,
                                       PdfTranscriptionService transcriptionService, SentenceChunker chunker) {
        this.contentRepository = contentRepository;
        this.splitPreviewService = splitPreviewService;
        this.transcriptionService = transcriptionService;
        this.chunker = chunker;
    }

    // transcribeModelId: pdf·ppt·pptx 에서만 의미(null·공백이면 서버 기본 PDF_TRANSCRIBE_MODEL_ID), md·txt 는 무시
    public SentenceSplitPreview preview(String memberId, String fileId, SentenceChunkOptions options,
                                        String transcribeModelId) {
        if (fileId == null || fileId.isBlank()) {
            throw new IllegalArgumentException("fileId는 필수입니다");
        }
        Content content = contentRepository.findById(fileId).orElseThrow(() -> new ContentNotFoundException(fileId));
        if (!content.isOwnedBy(memberId)) {
            throw new ContentAccessDeniedException();
        }
        FileType type = content.getFileType();
        String model = null;
        List<Chunk> chunks;
        switch (type) {
            case MD, TXT -> chunks = splitPreviewService.preview(memberId, fileId, null, null, null);
            case PDF, PPT, PPTX -> {
                model = transcribeModelId == null || transcribeModelId.isBlank()
                        ? transcriptionService.defaultModelId() : transcribeModelId.strip();
                chunks = transcriptionService.transcribe(content, model);
            }
            default -> throw new IllegalArgumentException("문장 청킹 미리보기는 md·txt·pdf·ppt·pptx 만 지원합니다: " + type);
        }
        return new SentenceSplitPreview(type, model, chunks.size(), chunker.chunk(chunks, options));
    }
}
