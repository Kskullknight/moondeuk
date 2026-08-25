package kr.moondeuk.api.review.workbench.domain;

// 문항의 출처 — 생성 입력이 된 청크 범위 [chunkStart, chunkEnd), 0-base. 구간별 출제 분포 계측의 근거.
public record Provenance(int chunkStart, int chunkEnd) {

    public Provenance {
        if (chunkStart < 0 || chunkEnd <= chunkStart) {
            throw new IllegalArgumentException("출처 범위가 잘못됨: [" + chunkStart + ", " + chunkEnd + ")");
        }
    }

    // 범위의 중간 청크 인덱스 — 위치 십분위 계산 기준
    public double midpoint() {
        return (chunkStart + chunkEnd - 1) / 2.0;
    }
}
