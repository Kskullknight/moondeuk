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
        return read(content, options, prompts, transcribeModelId, StagedProgress.NONE);
    }

    // 진행률(DEV-655) — 전사 형식은 전사 단계가 창 단위로 알리고, 원문 형식은 받는 즉시 읽기 끝(prepared)을 알린다
    public String read(Content content, StagedOptions options, StagedPrompts prompts, String transcribeModelId,
                       StagedProgress progress) {
        FileType fileType = content.getFileType();
        if (fileType == FileType.MD || fileType == FileType.TXT) {
            byte[] bytes = contentReader.download(content.getUrl());
            progress.prepared();
            return fileType == FileType.MD ? new String(bytes, StandardCharsets.UTF_8) : PlainTextSplitter.decode(bytes);
        }
        return transcribeStage.run(content, options, prompts, transcribeModelId, progress).text();
    }
}
