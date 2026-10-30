package kr.moondeuk.api.review.workbench.domain.staged;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import kr.moondeuk.api.review.generation.application.staged.RouteStage;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;

// 트랙 비교 실행(DEV-630) — 파일 하나를 운영 단계 기본값으로 전사·청킹하고, 청크마다 라우터 off(현행)·on(트랙) 결과를 나란히 둔다.
// 불변 레코드라 갱신은 with* 로 새 값을 만든다(레지스트리가 원자 교체). chunks 는 끝난 청크만, 청크 번호 순.
// cacheHit 는 전사·청킹을 캐시에서 가져왔는지, chunkCount 는 청킹이 낸 청크 수(청킹 전 0).
public record TrackCompareRun(
        String runId,
        String memberId,
        String fileId,
        String fileName,
        String label,
        Status status,
        boolean cacheHit,
        int chunkCount,
        List<ChunkPair> chunks,
        String error,
        Instant createdAt,
        Instant finishedAt
) {

    public enum Status { RUNNING, COMPLETED, FAILED }

    public TrackCompareRun {
        chunks = chunks == null ? List.of() : List.copyOf(chunks);
    }

    // 청크 하나의 off·on 결과 — text 는 청크 원문, pages 는 그 청크 문장들의 쪽 번호(쪽 정보 없는 자료는 빈 목록).
    // 분류 결과는 on.knowledgeType()·on.routeReason()
    public record ChunkPair(int index, String text, List<Integer> pages, ChunkOutcome off, ChunkOutcome on) {
        public ChunkPair {
            pages = pages == null ? List.of() : List.copyOf(pages);
        }
    }

    // trackCounts 는 on 쪽 지식 유형별 청크 수, fallbackCount 는 분류 폴백 청크 수, off/onQuizzes 는 완료 청크의 유지 문항 수 합
    public record Summary(Map<KnowledgeType, Integer> trackCounts, int fallbackCount, int offQuizzes, int onQuizzes) {
    }

    public static TrackCompareRun start(String runId, String memberId, String fileId, String fileName, String label,
                                        Instant now) {
        return new TrackCompareRun(runId, memberId, fileId, fileName, label, Status.RUNNING, false, 0, List.of(), null,
                now, null);
    }

    public TrackCompareRun withChunking(boolean cacheHit, int chunkCount) {
        return new TrackCompareRun(runId, memberId, fileId, fileName, label, status, cacheHit, chunkCount, chunks,
                error, createdAt, finishedAt);
    }

    public TrackCompareRun withPair(ChunkPair pair) {
        List<ChunkPair> next = new ArrayList<>(chunks);
        next.removeIf(existing -> existing.index() == pair.index());
        next.add(pair);
        next.sort(Comparator.comparingInt(ChunkPair::index));
        return new TrackCompareRun(runId, memberId, fileId, fileName, label, status, cacheHit, chunkCount, next,
                error, createdAt, finishedAt);
    }

    // on 쪽 청크 결과를 한꺼번에 바꾼다 — 단어장 파일 단위 선택(DEV-658)처럼 청크를 가로지르는 후처리용. 순서·개수는 유지해야 한다
    public TrackCompareRun mapOn(UnaryOperator<List<ChunkOutcome>> mapper) {
        List<ChunkOutcome> mapped = mapper.apply(chunks.stream().map(ChunkPair::on).toList());
        List<ChunkPair> next = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            ChunkPair pair = chunks.get(i);
            next.add(new ChunkPair(pair.index(), pair.text(), pair.pages(), pair.off(), mapped.get(i)));
        }
        return new TrackCompareRun(runId, memberId, fileId, fileName, label, status, cacheHit, chunkCount, next,
                error, createdAt, finishedAt);
    }

    public TrackCompareRun completed(Instant now) {
        return new TrackCompareRun(runId, memberId, fileId, fileName, label, Status.COMPLETED, cacheHit, chunkCount,
                chunks, null, createdAt, now);
    }

    public TrackCompareRun failed(String error, Instant now) {
        return new TrackCompareRun(runId, memberId, fileId, fileName, label, Status.FAILED, cacheHit, chunkCount,
                chunks, error, createdAt, now);
    }

    public boolean isOwnedBy(String memberId) {
        return this.memberId.equals(memberId);
    }

    public Summary summary() {
        Map<KnowledgeType, Integer> counts = new LinkedHashMap<>();
        int fallbacks = 0;
        int offQuizzes = 0;
        int onQuizzes = 0;
        for (ChunkPair pair : chunks) {
            ChunkOutcome on = pair.on();
            if (on != null && on.knowledgeType() != null) {
                counts.merge(on.knowledgeType(), 1, Integer::sum);
                if (on.routeReason() != null && on.routeReason().startsWith(RouteStage.FALLBACK_REASON_PREFIX)) {
                    fallbacks++;
                }
            }
            offQuizzes += keptOf(pair.off());
            onQuizzes += keptOf(on);
        }
        return new Summary(counts, fallbacks, offQuizzes, onQuizzes);
    }

    private static int keptOf(ChunkOutcome outcome) {
        return outcome != null && outcome.status() == ChunkStatus.COMPLETED ? outcome.kept().size() : 0;
    }
}
