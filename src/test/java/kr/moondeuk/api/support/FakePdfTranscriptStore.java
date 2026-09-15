package kr.moondeuk.api.support;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import kr.moondeuk.api.review.generation.infrastructure.ai.transcribe.PdfTranscript;
import kr.moondeuk.api.review.generation.infrastructure.ai.transcribe.PdfTranscriptStore;

// 실 S3 캐시 저장 금지 — 프로덕션 키 규칙을 흉내 내 메모리에 보관한다. saveCount로 캐시 미스 시 저장 여부를 검증한다.
public class FakePdfTranscriptStore implements PdfTranscriptStore {

    private final Map<String, PdfTranscript> transcripts = new ConcurrentHashMap<>();
    public int saveCount;

    @Override
    public Optional<PdfTranscript> load(String memberId, String contentId, String profile) {
        return Optional.ofNullable(transcripts.get(key(memberId, contentId, profile)));
    }

    @Override
    public void save(String memberId, String contentId, String profile, PdfTranscript transcript) {
        transcripts.put(key(memberId, contentId, profile), transcript);
        saveCount++;
    }

    private static String key(String memberId, String contentId, String profile) {
        return "member/%s/transcript/%s/%s/transcript.json".formatted(memberId, contentId, profile);
    }

    // 통합 테스트 위생용 — 케이스 사이에 캐시가 새지 않게 초기화한다
    public void clear() {
        transcripts.clear();
        saveCount = 0;
    }
}
