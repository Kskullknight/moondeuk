package kr.moondeuk.api.review.generation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.application.cluster.ClusterFileQuizGenerator;
import kr.moondeuk.api.review.generation.exception.TranscriptionEmptyException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

// PDF_TRANSCRIBE 경로(DEV-422): 텍스트로 변환된 청크를 클러스터 생성기로 그대로 넘기는 위임만 한다 — 얇은 어댑터라 목만으로 충분하다.
class PdfTranscribeQuizGeneratorTest {

    private static final Content PDF = Content.create("c1", "m", "deck.pdf", FileType.PDF, 30L, "https://s3/deck.pdf");

    @Test
    void 텍스트_변환_결과를_클러스터_생성기로_그대로_넘긴다() {
        PdfTranscriptionService transcriptionService = mock(PdfTranscriptionService.class);
        ClusterFileQuizGenerator clusterGenerator = mock(ClusterFileQuizGenerator.class);
        List<Chunk> chunks = List.of(Chunk.of("변환 텍스트 1"), Chunk.of("변환 텍스트 2"));
        List<QuizCommand> expected = List.of(new QuizCommand("Q", "A", List.of("A", "B", "C", "D")));
        when(transcriptionService.transcribe(PDF)).thenReturn(chunks);
        when(clusterGenerator.generateFromChunks(PDF, chunks)).thenReturn(expected);

        PdfTranscribeQuizGenerator generator = new PdfTranscribeQuizGenerator(transcriptionService, clusterGenerator);

        assertThat(generator.generate(PDF)).isEqualTo(expected);
    }

    @Test
    void 텍스트_변환_예외는_그대로_전파된다() {
        PdfTranscriptionService transcriptionService = mock(PdfTranscriptionService.class);
        ClusterFileQuizGenerator clusterGenerator = mock(ClusterFileQuizGenerator.class);
        when(transcriptionService.transcribe(PDF)).thenThrow(new TranscriptionEmptyException());

        PdfTranscribeQuizGenerator generator = new PdfTranscribeQuizGenerator(transcriptionService, clusterGenerator);

        assertThatThrownBy(() -> generator.generate(PDF)).isInstanceOf(TranscriptionEmptyException.class);
    }
}
