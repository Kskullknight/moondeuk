package kr.moondeuk.api.review.workbench.application.sentence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.application.sentence.SentenceChunker;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunkOptions;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.PdfTranscriptionService;
import kr.moondeuk.api.review.generation.application.SplitPreviewService;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.domain.sentence.BoundaryPlan;

// 문장 청킹 미리보기 — 파일 형식에 따라 원본 청크를 만들고(md·txt 분할 / pdf·ppt·pptx 텍스트 변환) 청커에 넘긴다. 저장 없음.
class SentenceSplitPreviewServiceTest {

    private final ContentRepository contentRepository = mock(ContentRepository.class);
    private final SplitPreviewService splitPreviewService = mock(SplitPreviewService.class);
    private final PdfTranscriptionService transcriptionService = mock(PdfTranscriptionService.class);
    private final SentenceChunker chunker = mock(SentenceChunker.class);
    private final SentenceSplitPreviewService service = new SentenceSplitPreviewService(contentRepository,
            splitPreviewService, transcriptionService, chunker);

    private static final SentenceChunkOptions OPTIONS = new SentenceChunkOptions(95, 4000, 300, 20, 1);
    private static final List<Chunk> CHUNKS = List.of(Chunk.of("문장 하나."), Chunk.of("문장 둘."));
    private static final SentenceChunking CHUNKING = new SentenceChunking(List.of(), new double[0], 0,
            new BoundaryPlan(List.of(), new double[0], List.of(), List.of(), 0, 0, List.of()), List.of(), OPTIONS);

    private Content content(String memberId, FileType type) {
        Content content = Content.create("file-1", memberId, "자료", type, 10L, "https://s3/x");
        when(contentRepository.findById("file-1")).thenReturn(Optional.of(content));
        return content;
    }

    @Nested
    class 원본_청크_준비 {

        @Test
        void 마크다운은_운영_분할기로_청크를_만들어_청커에_넘긴다() {
            // given
            content("m1", FileType.MD);
            when(splitPreviewService.preview("m1", "file-1", null, null, null)).thenReturn(CHUNKS);
            when(chunker.chunk(CHUNKS, OPTIONS)).thenReturn(CHUNKING);

            // when
            SentenceSplitPreview preview = service.preview("m1", "file-1", OPTIONS, null);

            // then
            assertThat(preview.fileType()).isEqualTo(FileType.MD);
            assertThat(preview.sourceChunkCount()).isEqualTo(2);
            assertThat(preview.transcribeModelId()).isNull();
            assertThat(preview.chunking()).isSameAs(CHUNKING);
            verify(transcriptionService, never()).transcribe(any(), anyString());
        }

        @Test
        void pdf는_텍스트_변환으로_청크를_만들고_모델이_비면_서버_기본_모델을_쓴다() {
            // given
            Content content = content("m1", FileType.PDF);
            when(transcriptionService.defaultModelId()).thenReturn("default-model");
            when(transcriptionService.transcribe(content, "default-model")).thenReturn(CHUNKS);
            when(chunker.chunk(CHUNKS, OPTIONS)).thenReturn(CHUNKING);

            // when
            SentenceSplitPreview preview = service.preview("m1", "file-1", OPTIONS, " ");

            // then
            assertThat(preview.fileType()).isEqualTo(FileType.PDF);
            assertThat(preview.transcribeModelId()).isEqualTo("default-model");
            verify(splitPreviewService, never()).preview(anyString(), anyString(), isNull(), isNull(), isNull());
        }

        @Test
        void pptx도_변환_대상이고_지정_모델은_공백을_벗겨_쓴다() {
            // given
            Content content = content("m1", FileType.PPTX);
            when(transcriptionService.transcribe(content, "luna")).thenReturn(CHUNKS);
            when(chunker.chunk(CHUNKS, OPTIONS)).thenReturn(CHUNKING);

            // when
            SentenceSplitPreview preview = service.preview("m1", "file-1", OPTIONS, " luna ");

            // then
            assertThat(preview.transcribeModelId()).isEqualTo("luna");
        }

        @Test
        void doc_docx는_지원하지_않아_400_계열_예외다() {
            // given
            content("m1", FileType.DOCX);

            // when & then
            assertThatThrownBy(() -> service.preview("m1", "file-1", OPTIONS, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("DOCX");
        }
    }

    @Nested
    class 검증 {

        @Test
        void fileId가_비면_예외다() {
            // when & then
            assertThatThrownBy(() -> service.preview("m1", " ", OPTIONS, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 없는_파일은_404_예외다() {
            // given
            when(contentRepository.findById("none")).thenReturn(Optional.empty());

            // when & then
            assertThatThrownBy(() -> service.preview("m1", "none", OPTIONS, null))
                    .isInstanceOf(ContentNotFoundException.class);
        }

        @Test
        void 남의_파일은_403_예외다() {
            // given
            content("owner", FileType.PDF);

            // when & then
            assertThatThrownBy(() -> service.preview("other", "file-1", OPTIONS, null))
                    .isInstanceOf(ContentAccessDeniedException.class);
            verify(chunker, never()).chunk(anyList(), any());
        }
    }
}
