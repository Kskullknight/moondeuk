package kr.moondeuk.api.review.generation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.SourceConversionException;
import kr.moondeuk.api.review.generation.exception.ConceptExtractionEmptyException;
import kr.moondeuk.api.review.generation.exception.NotQuizzableSourceException;
import kr.moondeuk.api.review.generation.exception.OpenAiApiException;
import kr.moondeuk.api.review.generation.exception.TranscriptionEmptyException;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;

class QuizGenerationFailureCodeTest {

    @Test
    void 유효_문항_없음_예외는_AI_ERROR로_축약한다() {
        // NoValidQuizException이 UNKNOWN으로 떨어지면 클라이언트가 사유 없는 실패로 안내한다 (DEV-568).
        assertThat(QuizGenerationFailureCode.from(new NoValidQuizException()))
                .isEqualTo(QuizGenerationFailureCode.AI_ERROR);
    }

    @Test
    void OpenAI_API_예외는_AI_ERROR로_축약한다() {
        // 운영 생성 경로가 OpenAI 를 쓰면(DEV-590) 429·5xx 소진이 UNKNOWN 으로 떨어져 클라이언트 안내가 사유 없음이 된다
        assertThat(QuizGenerationFailureCode.from(new OpenAiApiException("rate_limit_exceeded", 429, null)))
                .isEqualTo(QuizGenerationFailureCode.AI_ERROR);
        assertThat(QuizGenerationFailureCode.from(new OpenAiApiException(new RuntimeException("refused"))))
                .isEqualTo(QuizGenerationFailureCode.AI_ERROR);
    }

    // DEV-598 — 원인이 다른 "빈 결과"를 EMPTY_CONTENT 하나로 묶지 않고 나눠 클라이언트가 분기하게 한다.
    @Test
    void 출제_거절_예외는_NOT_QUIZZABLE_SOURCE로_축약한다() {
        // given
        NotQuizzableSourceException e = new NotQuizzableSourceException();

        // when
        QuizGenerationFailureCode code = QuizGenerationFailureCode.from(e);

        // then
        assertThat(code).isEqualTo(QuizGenerationFailureCode.NOT_QUIZZABLE_SOURCE);
    }

    @Test
    void 개념_추출_결과_없음_예외는_CONCEPT_EXTRACTION_EMPTY로_축약한다() {
        // given
        ConceptExtractionEmptyException e = new ConceptExtractionEmptyException();

        // when
        QuizGenerationFailureCode code = QuizGenerationFailureCode.from(e);

        // then
        assertThat(code).isEqualTo(QuizGenerationFailureCode.CONCEPT_EXTRACTION_EMPTY);
    }

    @Test
    void 전사_결과_없음_예외는_TRANSCRIPTION_EMPTY로_축약한다() {
        // given
        TranscriptionEmptyException e = new TranscriptionEmptyException();

        // when
        QuizGenerationFailureCode code = QuizGenerationFailureCode.from(e);

        // then
        assertThat(code).isEqualTo(QuizGenerationFailureCode.TRANSCRIPTION_EMPTY);
    }

    @Test
    void 원본_변환_실패는_PDF_PARSE_FAILED로_축약한다() {
        // given: 단계 경로가 docx 를 PDF 로 렌더하다 실패한 경우 — 파일 교체가 필요한 사유
        SourceConversionException e = new SourceConversionException(FileType.DOCX, "렌더링 실패", null);

        // when
        QuizGenerationFailureCode code = QuizGenerationFailureCode.from(e);

        // then
        assertThat(code).isEqualTo(QuizGenerationFailureCode.PDF_PARSE_FAILED);
    }
}
