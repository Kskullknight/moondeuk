package kr.moondeuk.api.review.report.domain;

import lombok.Getter;

import java.time.Instant;
import java.util.UUID;

// 획독 기록(DEV-626). 획독 = 폴더의 활성 퀴즈가 있는 주제를 모두 1회 이상 푸는 단위.
// completedAt 이 null 이면 진행 중(폴더당 하나), 채워지면 리포트가 열리는 끝난 획독이다.
// 리포트 내용은 저장하지 않고 열 때 periodStart ~ completedAt 기간의 풀이로 계산한다.
@Getter
public class FolderReport {

    String id;
    String folderId;
    int cycleNo;
    Instant periodStart;
    Instant completedAt;
    Instant readAt;

    FolderReport(String id, String folderId, int cycleNo, Instant periodStart, Instant completedAt, Instant readAt) {
        this.id = id;
        this.folderId = folderId;
        this.cycleNo = cycleNo;
        this.periodStart = periodStart;
        this.completedAt = completedAt;
        this.readAt = readAt;
    }

    /** 새 획독 시작 — (folderId, cycleNo) 유니크 키가 동시 시작을 한 행으로 막는다. */
    public static FolderReport start(String folderId, int cycleNo, Instant periodStart) {
        return new FolderReport(UUID.randomUUID().toString(), folderId, cycleNo, periodStart, null, null);
    }

    public static FolderReport reconstitute(String id, String folderId, int cycleNo, Instant periodStart,
                                            Instant completedAt, Instant readAt) {
        return new FolderReport(id, folderId, cycleNo, periodStart, completedAt, readAt);
    }

    public boolean isInProgress() {
        return completedAt == null;
    }

    /**
     * 완료 판정·집계 윈도의 하한(exclusive, reviewed_at > from).
     * 첫 회독은 하한이 없다(폴더의 모든 회독 풀이) — periodStart 는 시작 시점에 본 가장 이른 풀이 시각이라
     * 결과는 같지만, 첫 풀이들이 동시에 올라오면 시작 경쟁에 진 요청의 더 이른 행이 그 뒤에 커밋될 수 있어
     * periodStart 에 묶으면 그 행이 영영 빠진다(DEV-659). 두 번째 회독부터는 직전 완료 시각 —
     * 같은 초의 행은 직전 회독 몫이므로 exclusive 그대로.
     */
    public Instant windowFrom() {
        return cycleNo == 1 ? Instant.EPOCH : periodStart;
    }

    public FolderReport complete(Instant at) {
        return new FolderReport(id, folderId, cycleNo, periodStart, at, readAt);
    }

    public FolderReport markRead(Instant at) {
        return new FolderReport(id, folderId, cycleNo, periodStart, completedAt, at);
    }
}
