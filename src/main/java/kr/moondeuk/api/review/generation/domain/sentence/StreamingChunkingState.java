package kr.moondeuk.api.review.generation.domain.sentence;

import java.util.List;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;

// 증분 streaming 판정의 상태(DEV-694) — 큐의 청킹 워커가 창 하나를 처리할 때마다 generation_chunking.state_json 에 저장한다.
// 불변 값이라 처리 중 실패해도 저장된 이전 상태는 그대로다. 필드(전역 문장 번호 기준):
//   params              판정 설정 지문 — 다른 설정의 판정기는 이 상태를 이어 쓰지 않는다
//   nextWindow          다음에 받아야 할 창 번호 / received 받은 문장 수 / stepped 판정을 돈 문장 수(거리가 확정된 만큼)
//   openStart, acc      열린 구간의 시작과 누적 글자 수(StreamingBoundaryDetector.detect 의 start·acc)
//   sentenceBase+sentences   보류 구간·열린 구간·아직 판정 안 한 문장 — sentenceBase 가 sentences[0] 의 전역 번호
//   distanceBase+distances   열린 구간 안 경계 거리 d[distanceBase..]
//   embeddingBase+embeddings 다음 경계 거리를 계산하는 데 필요한 꼬리 임베딩 — 재임베딩 비결정성을 피하려 벡터를 보관(최대 2·window−1 개)
//   pending             방출했지만 min 병합 대비로 보류 중인 세그먼트(없으면 null)
//   nextSeq             다음 청크 번호(1-base) / tauCuts·maxCuts·mergedCuts 판정 컷 수(관측용) / finished 문서 끝 처리 여부
public record StreamingChunkingState(
        Params params,
        int nextWindow,
        int received,
        int stepped,
        int openStart,
        int acc,
        int sentenceBase,
        List<Fragment> sentences,
        int distanceBase,
        List<Double> distances,
        int embeddingBase,
        List<float[]> embeddings,
        Pending pending,
        int nextSeq,
        int tauCuts,
        int maxCuts,
        int mergedCuts,
        boolean finished) {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public StreamingChunkingState {
        sentences = List.copyOf(sentences);
        distances = List.copyOf(distances);
        embeddings = List.copyOf(embeddings);
    }

    public record Params(int maxChars, int minChars, double tau, int decideChars, int window) {
    }

    // [start, end) 전역 문장 범위, emittedAt 은 이 모양으로 닫힌 창
    public record Pending(int start, int end, int emittedAt) {
    }

    public static StreamingChunkingState initial(Params params) {
        return new StreamingChunkingState(params, 0, 0, 0, 0, 0, 0, List.of(), 0, List.of(), 0, List.of(), null,
                1, 0, 0, 0, false);
    }

    public String toJson() {
        try {
            return MAPPER.writeValueAsString(this);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("청킹 상태 직렬화 실패", e);
        }
    }

    public static StreamingChunkingState fromJson(String json) {
        try {
            return MAPPER.readValue(json, StreamingChunkingState.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("청킹 상태를 읽을 수 없음", e);
        }
    }
}
