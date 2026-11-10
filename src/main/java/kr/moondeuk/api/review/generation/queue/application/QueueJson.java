package kr.moondeuk.api.review.generation.queue.application;

import java.util.List;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.domain.staged.VocabEntry;

// 큐 경로 행의 JSON 컬럼(DEV-694) — generation_chunk.sentences_json·vocab_json, generation_batch.concepts_json·generated_json·
// verdicts_json. 재전달·재시작 뒤 다음 단계가 같은 값으로 이어 가도록 레코드를 그대로 왕복한다.
// 모르는 필드는 무시한다(DEV-705) — 배포 구간에 신 태스크가 필드를 더해 저장한 행을 구 태스크가 이어 읽어도 깨지지 않게(필드는 "추가만").
final class QueueJson {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    // 묶음 개념 — conceptId 는 concept 행 ID, index 는 청크 안 1-base 개념 번호(문항 conceptIndex 를 되돌릴 때)
    record BatchConcept(String conceptId, int index, String name, String definition) {
    }

    private QueueJson() {
    }

    static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("큐 행 JSON 직렬화 실패", e);
        }
    }

    static List<Fragment> sentences(String json) {
        return read(json, new TypeReference<>() {
        });
    }

    static List<BatchConcept> concepts(String json) {
        return read(json, new TypeReference<>() {
        });
    }

    static List<GeneratedQuiz> quizzes(String json) {
        return read(json, new TypeReference<>() {
        });
    }

    static List<FilterVerdict> verdicts(String json) {
        return read(json, new TypeReference<>() {
        });
    }

    static List<VocabEntry> vocab(String json) {
        return read(json, new TypeReference<>() {
        });
    }

    private static <T> T read(String json, TypeReference<T> type) {
        try {
            return MAPPER.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("큐 행 JSON 을 읽을 수 없음", e);
        }
    }
}
