package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk;

// 퀴즈 생성 LLM 호출에 넘길 문서 조각. 저자가 그은 구조 경계(헤더)로 잘린 단위이며,
// 생성이 끝나면 버려지는 일시적 값이라 저장·식별 정보는 갖지 않는다.
public class Chunk {

    private final String text;

    private Chunk(String text) {
        this.text = text;
    }

    public static Chunk of(String text) {
        return new Chunk(text);
    }

    public String getText() {
        return text;
    }
}
