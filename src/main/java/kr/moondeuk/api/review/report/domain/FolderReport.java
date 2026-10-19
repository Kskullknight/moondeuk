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

    public FolderReport complete(Instant at) {
        return new FolderReport(id, folderId, cycleNo, periodStart, at, readAt);
    }

    public FolderReport markRead(Instant at) {
        return new FolderReport(id, folderId, cycleNo, periodStart, completedAt, at);
    }
}
