package kr.moondeuk.api.review.generation.infrastructure.ai;

import java.util.ArrayList;
import java.util.List;

// 텍스트 임베딩 포트 — 세그먼트 경계 판정·문항 중복 계측용.
public interface EmbeddingClient {

    float[] embed(String text);

    // 여러 텍스트를 한 번에 임베딩한다. 반환 순서는 입력 순서와 같다.
    // 기본 구현은 순차 — 구현체가 병렬화한다 (TitanEmbeddingClient). 람다 fake도 그대로 쓸 수 있도록 default.
    default List<float[]> embedAll(List<String> texts) {
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (String text : texts) {
            vectors.add(embed(text));
        }
        return vectors;
    }
}
