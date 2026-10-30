package kr.moondeuk.api.review.report.domain;

import lombok.Getter;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

// 획독 기록(DEV-626). 획독 = 폴더의 활성 퀴즈가 있는 주제를 모두 1회 이상 푸는 단위.
// completedAt 이 null 이면 진행 중(폴더당 하나), 채워지면 리포트가 열리는 끝난 획독이다.
// 리포트 내용은 저장하지 않고 열 때 계산한다 — 집계 윈도는 windowFrom ~ completedAt, 표시 기간은 periodStart ~ completedAt.
@Getter
public class FolderReport {

    String id;
    String folderId;
    int cycleNo;
    Instant periodStart;
    Instant completedAt;
    Instant readAt;
    // 이 회독이 시작될 때 폴더의 regenerated_at 스냅샷(DEV-634) — 창 하한. null = 재생성 전에 시작한 회독
    Instant regeneratedAt;

    FolderReport(String id, String folderId, int cycleNo, Instant periodStart, Instant completedAt, Instant readAt,
                 Instant regeneratedAt) {
        this.id = id;
        this.folderId = folderId;
        this.cycleNo = cycleNo;
        this.periodStart = periodStart;
        this.completedAt = completedAt;
        this.readAt = readAt;
        this.regeneratedAt = regeneratedAt;
    }

    /** 새 획독 시작 — (folderId, cycleNo) 유니크 키가 동시 시작을 한 행으로 막는다. 재생성된 적 없는 폴더용. */
    public static FolderReport start(String folderId, int cycleNo, Instant periodStart) {
        return start(folderId, cycleNo, periodStart, null);
    }

    /** regeneratedAt = 시작 시점의 폴더 regenerated_at(없으면 null) — 이 회독 창의 하한으로 고정된다. */
    public static FolderReport start(String folderId, int cycleNo, Instant periodStart, Instant regeneratedAt) {
        return new FolderReport(UUID.randomUUID().toString(), folderId, cycleNo, periodStart, null, null,
                regeneratedAt);
    }

    public static FolderReport reconstitute(String id, String folderId, int cycleNo, Instant periodStart,
                                            Instant completedAt, Instant readAt) {
        return reconstitute(id, folderId, cycleNo, periodStart, completedAt, readAt, null);
    }

    public static FolderReport reconstitute(String id, String folderId, int cycleNo, Instant periodStart,
                                            Instant completedAt, Instant readAt, Instant regeneratedAt) {
        return new FolderReport(id, folderId, cycleNo, periodStart, completedAt, readAt, regeneratedAt);
    }

    public boolean isInProgress() {
        return completedAt == null;
    }

    /** 지금 폴더의 회독 번호와 창 하한(exclusive). 회독 완료 판정(FolderReportTracker)과 같은 규칙(DEV-682) —
     *  진행 중 회독이 유효하면 그 창, 없거나 낡았으면 판정이 다음에 시작할 회독의 창. */
    public record CurrentCycle(int cycleNo, Instant windowFrom) {
    }

    /** folderHistory 는 같은 폴더의 리포트들, folderRegeneratedAt 은 폴더의 현재 regenerated_at(없으면 null). */
    public static CurrentCycle currentCycle(List<FolderReport> folderHistory, Instant folderRegeneratedAt) {
        FolderReport inProgress = folderHistory.stream().filter(FolderReport::isInProgress).findFirst().orElse(null);
        if (inProgress != null && !inProgress.isStaleAgainst(folderRegeneratedAt)) {
            return new CurrentCycle(inProgress.cycleNo, inProgress.windowFrom(folderHistory));
        }
        List<FolderReport> completed = folderHistory.stream().filter(report -> !report.isInProgress()).toList();
        return new CurrentCycle(nextCycleNo(completed), nextCycleWindowFrom(completed, folderRegeneratedAt));
    }

    /** 진행 중 회독이 최신 재생성보다 이른 스냅샷으로 시작했는가 — 재생성이 지웠어야 할 낡은 행(DEV-634 경쟁). */
    public boolean isStaleAgainst(Instant folderRegeneratedAt) {
        return folderRegeneratedAt != null
                && (regeneratedAt == null || regeneratedAt.isBefore(folderRegeneratedAt));
    }

    /** completedHistory = 진행 중 행이 없는 cycle_no 내림차순 기록. */
    public static int nextCycleNo(List<FolderReport> completedHistory) {
        return completedHistory.isEmpty() ? 1 : completedHistory.get(0).cycleNo + 1;
    }

    /** 다음 회독 창 하한 — 직전 완료 시각(첫 회독은 EPOCH)과 폴더 재생성 시각 중 늦은 쪽. 시작 뒤 windowFrom 과 같은 값이다. */
    public static Instant nextCycleWindowFrom(List<FolderReport> completedHistory, Instant folderRegeneratedAt) {
        Instant previousCompletedAt = completedHistory.isEmpty() ? Instant.EPOCH : completedHistory.get(0).completedAt;
        if (folderRegeneratedAt != null && folderRegeneratedAt.isAfter(previousCompletedAt)) {
            return folderRegeneratedAt;
        }
        return previousCompletedAt;
    }

    /**
     * 완료 판정·집계 윈도의 하한(exclusive, reviewed_at > from). folderHistory 는 같은 폴더의 리포트들.
     * periodStart(그 회독의 첫 회독 풀이 시각, DEV-659)가 아니라 직전 완료 시각에 묶는다 — 첫 풀이들이 동시에
     * 올라오면 시작 경쟁에 진 요청의 더 이른 행이 periodStart 조회 뒤에 커밋될 수 있어 periodStart 에 묶으면
     * 그 행이 영영 빠진다. 첫 회독은 하한 없음(폴더의 모든 회독 풀이), 이후는 직전 완료 시각 —
     * 같은 초의 행은 직전 회독 몫이므로 exclusive.
     *
     * <p>이 회독이 시작될 때의 폴더 재생성 시각 스냅샷(regeneratedAt)이 기본 하한보다 늦으면 그것이 하한이다(DEV-634) —
     * 옛 세트의 풀이가 재생성 뒤 회독으로 새지 않게 한다. 폴더의 현재 값이 아니라 리포트별 스냅샷을 쓰므로
     * 이후 재생성이 몇 번 일어나도 이미 열린 리포트의 창은 바뀌지 않는다(옛 리포트 보존, §4.10-4).
     */
    public Instant windowFrom(List<FolderReport> folderHistory) {
        Instant base = baseWindowFrom(folderHistory);
        // 스냅샷은 회독 시작 때 찍으므로 완료보다 앞선다 — 완료 비교는 방어용
        boolean applies = regeneratedAt != null
                && (completedAt == null || regeneratedAt.isBefore(completedAt))
                && regeneratedAt.isAfter(base);
        return applies ? regeneratedAt : base;
    }

    private Instant baseWindowFrom(List<FolderReport> folderHistory) {
        if (cycleNo == 1) {
            return Instant.EPOCH;
        }
        return folderHistory.stream()
                .filter(report -> report.cycleNo == cycleNo - 1 && !report.isInProgress())
                .findFirst()
                .map(FolderReport::getCompletedAt)
                .orElse(periodStart);
    }

    public FolderReport complete(Instant at) {
        return new FolderReport(id, folderId, cycleNo, periodStart, at, readAt, regeneratedAt);
    }

    public FolderReport markRead(Instant at) {
        return new FolderReport(id, folderId, cycleNo, periodStart, completedAt, at, regeneratedAt);
    }
}
