package kr.moondeuk.api.review.workbench.domain;

import java.util.List;

// 문항의 출처 — 생성 입력이 된 청크 범위 [chunkStart, chunkEnd), 0-base. 구간별 출제 분포 계측의 근거.
// chunks가 있으면 흩어진 출처(클러스터): 멤버 인덱스 목록(정렬·중복 없음)이고 [start,end)는 그 포락 구간이다.
public record Provenance(int chunkStart, int chunkEnd, List<Integer> chunks) {

    public Provenance {
        if (chunkStart < 0 || chunkEnd <= chunkStart) {
            throw new IllegalArgumentException("출처 범위가 잘못됨: [" + chunkStart + ", " + chunkEnd + ")");
        }
        if (chunks != null) {
            if (chunks.isEmpty()) {
                throw new IllegalArgumentException("흩어진 출처의 청크 목록이 비어 있음");
            }
            chunks = List.copyOf(chunks);
        }
    }

    // 연속 구간 출처 — 세그먼트 파이프라인(refine·semantic)
    public Provenance(int chunkStart, int chunkEnd) {
        this(chunkStart, chunkEnd, null);
    }

    // 흩어진 출처 — 클러스터 파이프라인. 정렬·중복 제거 후 포락 구간을 계산한다.
    public static Provenance scattered(List<Integer> chunkIndices) {
        if (chunkIndices == null || chunkIndices.isEmpty()) {
            throw new IllegalArgumentException("흩어진 출처의 청크 목록이 비어 있음");
        }
        List<Integer> sorted = chunkIndices.stream().distinct().sorted().toList();
        if (sorted.get(0) < 0) {
            throw new IllegalArgumentException("청크 인덱스는 0 이상이어야 함: " + sorted.get(0));
        }
        return new Provenance(sorted.get(0), sorted.get(sorted.size() - 1) + 1, sorted);
    }

    // 위치 십분위 계산 기준 — 연속 구간은 가운데, 흩어진 출처는 멤버 인덱스의 중앙값(짝수면 가운데 둘의 평균)
    public double midpoint() {
        if (chunks == null) {
            return (chunkStart + chunkEnd - 1) / 2.0;
        }
        int mid = chunks.size() / 2;
        if (chunks.size() % 2 == 1) {
            return chunks.get(mid);
        }
        return (chunks.get(mid - 1) + chunks.get(mid)) / 2.0;
    }
}
