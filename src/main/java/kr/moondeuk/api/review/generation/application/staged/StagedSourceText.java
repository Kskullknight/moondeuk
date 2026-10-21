package kr.moondeuk.api.review.generation.application.staged;

import java.nio.charset.StandardCharsets;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.PlainTextSplitter;

// 단계 경로의 형식별 원문 텍스트 — pdf·ppt·pptx·doc·docx 는 창 전사본(쪽마다 <<<PAGE n>>>, docx 는 PdfSlicingService 가 렌더),
// md·txt(노션 포함)는 원문 그대로(쪽 구분 없음). 운영 생성(StagedQuizGenerator)과 워크벤치 트랙 비교(DEV-630)가 같은 입력을 쓰도록 뺐다.
@Component
public class StagedSourceText {

    private final TranscribeStage transcribeStage;
    private final S3ContentReader contentReader;

    // 파라미터 이름 s3ContentReader가 BedrockConfig의 프리사인 불요 private reader 빈을 선택한다
    public StagedSourceText(TranscribeStage transcribeStage, S3ContentReader s3ContentReader) {
        this.transcribeStage = transcribeStage;
        this.contentReader = s3ContentReader;
    }

    public String read(Content content, StagedOptions options, StagedPrompts prompts, String transcribeModelId) {
        FileType fileType = content.getFileType();
        return switch (fileType) {
            case PDF, PPT, PPTX, DOC, DOCX -> transcribeStage.run(content, options, prompts, transcribeModelId).text();
            case MD -> new String(contentReader.download(content.getUrl()), StandardCharsets.UTF_8);
            case TXT -> PlainTextSplitter.decode(contentReader.download(content.getUrl()));
        };
    }
}
