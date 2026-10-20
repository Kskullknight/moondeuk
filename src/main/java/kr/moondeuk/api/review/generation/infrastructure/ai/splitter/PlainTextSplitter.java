package kr.moondeuk.api.review.generation.infrastructure.ai.splitter;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy.SplitStrategy;

// 평문(txt) 스플리터 — 바이트를 문자열로 디코딩해 마크다운 전략 체인에 그대로 넘긴다 (DEV-422).
// 헤더가 없으면 헤더 절단은 섹션 1개를 내고 섹션 상한 절단이 문단·줄·문장 경계로 나눈다 — 전략은 바꾸지 않는다.
// 디코딩: UTF-8(BOM 제거) 우선, 깨지면 CP949 폴백 — 한국어 메모장 txt 가 CP949 인 경우가 흔하다.
public class PlainTextSplitter implements FileSplitter {

    private static final Charset CP949 = Charset.forName("MS949");

    private final S3ContentReader contentReader;
    private final SplitStrategy strategy;

    public PlainTextSplitter(S3ContentReader contentReader, SplitStrategy strategy) {
        this.contentReader = contentReader;
        this.strategy = strategy;
    }

    @Override
    public List<Chunk> splitFile(Content content) {
        return strategy.split(decode(contentReader.download(content.getUrl())));
    }

    public static String decode(byte[] bytes) {
        int offset = hasUtf8Bom(bytes) ? 3 : 0;
        ByteBuffer buffer = ByteBuffer.wrap(bytes, offset, bytes.length - offset);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(buffer).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, offset, bytes.length - offset, CP949);
        }
    }

    private static boolean hasUtf8Bom(byte[] bytes) {
        return bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF;
    }
}
