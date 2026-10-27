package kr.moondeuk.api.review.generation.domain;

import kr.moondeuk.api.content.exception.SourceConversionException;
import kr.moondeuk.api.review.generation.exception.AiResponseException;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.exception.ConceptExtractionEmptyException;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.InvalidQuizChoicesException;
import kr.moondeuk.api.review.generation.exception.NotQuizzableSourceException;
import kr.moondeuk.api.review.generation.exception.OpenAiApiException;
import kr.moondeuk.api.review.generation.exception.PdfParseException;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.exception.S3DownloadException;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import kr.moondeuk.api.review.generation.exception.TranscriptionEmptyException;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;

/**
 * 퀴즈 생성 잡(파일 단위·폴더 단위) 실패 사유 코드 — 클라이언트 분기용 안정 식별자.
 *
 * <p>{@code errorMessage} 는 사람용 문장이라 문구가 바뀌면 클라이언트의 키워드 매칭이 조용히 깨진다
 * (Android 정합성 점검 2026-08-28 — "콘텐츠가 없어" 문구가 힌트와 어긋나 내용 없음 화면이 한 번도 안 떴다).
 * 클라이언트는 이 코드로 분기하고 {@code errorMessage} 는 표시용으로만 쓴다.
 *
 * <p>값은 API 계약이다 — 이름을 바꾸면 클라이언트 분기가 깨진다. 새 사유는 값을 추가하고 문서(API.md §3.4)에 기록한다.
 */
public enum QuizGenerationFailureCode {
    /** 원본 입력이 실제로 빔(본문·마크다운·청크 없음) — 재시도 무의미, 다른 자료 선택 안내. */
    EMPTY_CONTENT,
    /** 입력은 있으나 생성 모델이 출제를 거절(빈 배열·거절 안내만)하거나 모든 클러스터가 거절됨 — 재시도 무의미. */
    NOT_QUIZZABLE_SOURCE,
    /** 개념 추출 결과가 빔(클러스터 경로) — 재시도 무의미. */
    CONCEPT_EXTRACTION_EMPTY,
    /** 모든 창의 전사 결과가 빔(손글씨·저화질 스캔 등) — 재시도 무의미, 다른 자료 선택 안내. */
    TRANSCRIPTION_EMPTY,
    /** PDF 자체를 읽을 수 없음(손상·암호화 등), 또는 doc·docx 를 PDF 로 렌더하지 못함 — 파일 교체 필요. */
    PDF_PARSE_FAILED,
    /** PDF 처리 과정(슬라이스·저장) 실패 — 재시도 가능. */
    PDF_PROCESSING_FAILED,
    /** 원본 콘텐츠를 찾을 수 없거나 접근 불가(삭제·권한). */
    SOURCE_UNAVAILABLE,
    /** AI 호출(Bedrock·OpenAI)·응답 파싱 실패 — 재시도 가능. */
    AI_ERROR,
    /** 생성 결과의 객관식 보기가 정책에 맞지 않음(폴더 단계) — 재시도 가능. */
    INVALID_CHOICES,
    /** 재생성 결과가 0문항(DEV-634) — 기존 폴더는 그대로 두고 재시도 가능. */
    REGENERATION_EMPTY,
    /** 그 외 — 재시도 가능. */
    UNKNOWN;

    /** 잡 실행 중 잡힌 예외를 코드로 축약한다. 알 수 없는 예외는 {@link #UNKNOWN}. */
    public static QuizGenerationFailureCode from(Throwable e) {
        if (e instanceof EmptyQuizSourceException) return EMPTY_CONTENT;
        if (e instanceof NotQuizzableSourceException) return NOT_QUIZZABLE_SOURCE;
        if (e instanceof ConceptExtractionEmptyException) return CONCEPT_EXTRACTION_EMPTY;
        if (e instanceof TranscriptionEmptyException) return TRANSCRIPTION_EMPTY;
        if (e instanceof PdfParseException || e instanceof SourceConversionException) return PDF_PARSE_FAILED;
        if (e instanceof PdfProcessingException) return PDF_PROCESSING_FAILED;
        if (e instanceof ContentNotFoundException || e instanceof ContentAccessDeniedException
                || e instanceof S3DownloadException) return SOURCE_UNAVAILABLE;
        if (e instanceof BedrockApiException || e instanceof OpenAiApiException || e instanceof AiResponseException
                || e instanceof QuizJsonParseException || e instanceof TokenCountException
                || e instanceof NoValidQuizException) return AI_ERROR;
        if (e instanceof InvalidQuizChoicesException) return INVALID_CHOICES;
        return UNKNOWN;
    }
}
