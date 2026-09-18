package kr.moondeuk.api.review.generation.application;

import java.util.List;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.application.cluster.ClusterFileQuizGenerator;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

// 운영 PDF_TRANSCRIBE 경로(DEV-422): pdf·pptx 를 페이지 창별로 변환한 텍스트 청크를 클러스터 생성기의
// generateFromChunks로 그대로 흘려보낸다 — 청킹은 텍스트 변환 단계(PdfTranscriptionService)에서 이미 끝났다.
@Component
public class PdfTranscribeQuizGenerator {

    private final PdfTranscriptionService transcriptionService;
    private final ClusterFileQuizGenerator clusterGenerator;

    public PdfTranscribeQuizGenerator(PdfTranscriptionService transcriptionService,
                                      ClusterFileQuizGenerator clusterGenerator) {
        this.transcriptionService = transcriptionService;
        this.clusterGenerator = clusterGenerator;
    }

    public List<QuizCommand> generate(Content content) {
        return clusterGenerator.generateFromChunks(content, transcriptionService.transcribe(content));
    }
}
