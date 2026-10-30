package kr.moondeuk.api.review.workbench.application.sentence;

import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking;
import kr.moondeuk.api.content.domain.FileType;

// 문장 청킹 미리보기 결과 — 어떤 원본(형식·변환 모델·원본 청크 수)에서 청킹했는지와 청킹 결과.
public record SentenceSplitPreview(FileType fileType, String transcribeModelId, int sourceChunkCount,
                                   SentenceChunking chunking) {
}
