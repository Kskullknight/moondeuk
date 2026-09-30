package kr.moondeuk.api.review.generation.exception;

import kr.moondeuk.api.content.exception.SourceSizeLimitExceededException;

// WHOLE_FILE(통째 전송) 경로의 문서 바이트 상한 초과 (DEV-422).
// Bedrock Converse 문서당 한도(4.5MB)를 넘는 문서는 토큰 게이트를 통과해도 provider 가 ValidationException 으로
// 거부하므로(재시도해도 영구 실패), 생성 시작 시점에 400 SOURCE_SIZE_EXCEEDED 로 돌려준다.
// 업로드 한도(30MB)와 독립된 축이며 분할 경로(cluster·PDF 슬라이스)에는 적용하지 않는다.
public class LlmDocumentSizeLimitExceededException extends SourceSizeLimitExceededException {

    public LlmDocumentSizeLimitExceededException(String fileId, long actualBytes, long limitBytes) {
        super("문서가 LLM 문서당 한도를 초과했습니다. fileId=%s, actual=%d, limit=%d"
                .formatted(fileId, actualBytes, limitBytes), actualBytes, limitBytes);
    }
}
