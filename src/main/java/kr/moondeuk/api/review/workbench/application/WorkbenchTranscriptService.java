package kr.moondeuk.api.review.workbench.application;

import java.util.List;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import kr.moondeuk.api.content.application.TextFileSaveService;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.PdfTranscriptionService;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import lombok.extern.slf4j.Slf4j;

// pdf·ppt·pptx 의 텍스트 변환 결과를 회원의 마크다운 파일로 저장한다 — 다음 실행부터 그 md 를 고르면 변환 단계 없이
// 분할(md 경로)부터 돈다. 변환은 PdfTranscriptionService 캐시(파일·모델 프로필)를 그대로 쓰므로 이미 변환한 파일·모델이면
// LLM 호출이 없고, 처음이면 그 자리에서 변환한다. 페이지 창 텍스트는 빈 줄로 잇는다(전사 결과가 마크다운이라 md 분할이 제목을 따라간다).
@Slf4j
@Service
public class WorkbenchTranscriptService {

    static final String TRANSCRIPT_SUFFIX = ".전사";
    static final String PAGE_JOIN = "\n\n";

    private final ContentRepository contentRepository;
    private final PdfTranscriptionService transcriptionService;
    private final TextFileSaveService textFileSaveService;

    public WorkbenchTranscriptService(ContentRepository contentRepository,
                                      PdfTranscriptionService transcriptionService,
                                      TextFileSaveService textFileSaveService) {
        this.contentRepository = contentRepository;
        this.transcriptionService = transcriptionService;
        this.textFileSaveService = textFileSaveService;
    }

    // transcribeModelId: 캐시 프로필에 들어가는 변환 모델 — 실행 슬롯에서 쓴 모델과 같아야 캐시를 맞춘다. null·공백이면 서버 기본
    public Content saveAsMarkdown(String memberId, String fileId, String transcribeModelId) {
        Content content = contentRepository.findById(fileId).orElseThrow(() -> new ContentNotFoundException(fileId));
        if (!content.isOwnedBy(memberId)) {
            throw new ContentAccessDeniedException();
        }
        if (!isTranscribed(content.getFileType())) {
            throw new IllegalArgumentException("텍스트 변환 결과 저장은 pdf·ppt·pptx 파일만 지원합니다: " + content.getFileType());
        }
        List<Chunk> chunks = transcriptionService.transcribe(content, transcribeModelId);
        String markdown = chunks.stream().map(Chunk::getText).map(String::strip).collect(Collectors.joining(PAGE_JOIN));
        Content saved = textFileSaveService.saveMarkdown(memberId, baseName(content.getName()) + TRANSCRIPT_SUFFIX,
                markdown);
        log.info("텍스트 변환 결과를 마크다운으로 저장 [source={}, saved={}, windows={}, chars={}]", fileId, saved.getId(),
                chunks.size(), markdown.length());
        return saved;
    }

    static String baseName(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private static boolean isTranscribed(FileType fileType) {
        return fileType == FileType.PDF || fileType == FileType.PPT || fileType == FileType.PPTX;
    }
}
