package kr.moondeuk.api.review.report.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// 회독 창 하한(DEV-634) — 회독 시작 때 찍은 폴더 regenerated_at 스냅샷이 옛 세트의 풀이를 그 회독에서 떼어낸다.
class FolderReportWindowTest {

    private static final String FOLDER = "folder-1";
    private static final Instant OCT_10 = Instant.parse("2026-10-10T00:00:00Z");
    private static final Instant OCT_13 = Instant.parse("2026-10-13T00:00:00Z");
    private static final Instant OCT_20 = Instant.parse("2026-10-20T00:00:00Z");
    private static final Instant OCT_25 = Instant.parse("2026-10-25T00:00:00Z");
    private static final Instant OCT_28 = Instant.parse("2026-10-28T00:00:00Z");

    @Test
    void 재생성_전에_시작한_리포트의_창은_기본_하한이다() {
        // 스냅샷 없음(재생성 전 시작) — 이후 폴더가 재생성돼도 창은 그대로
        FolderReport cycle1 = FolderReport.start(FOLDER, 1, OCT_10).complete(OCT_13);

        assertThat(cycle1.windowFrom(List.of(cycle1))).isEqualTo(Instant.EPOCH);
    }

    @Test
    void 재생성_뒤_시작해_완료된_리포트의_창_하한은_재생성_시각이다() {
        FolderReport cycle1 = FolderReport.start(FOLDER, 1, OCT_10).complete(OCT_13);
        FolderReport cycle2 = FolderReport.start(FOLDER, 2, OCT_20, OCT_20).complete(OCT_25);

        assertThat(cycle2.windowFrom(List.of(cycle2, cycle1))).isEqualTo(OCT_20);
    }

    @Test
    void 진행_중_리포트의_창_하한도_재생성_시각이다() {
        FolderReport cycle1 = FolderReport.start(FOLDER, 1, OCT_10).complete(OCT_13);
        FolderReport cycle2 = FolderReport.start(FOLDER, 2, OCT_25, OCT_20);

        assertThat(cycle2.windowFrom(List.of(cycle2, cycle1))).isEqualTo(OCT_20);
    }

    @Test
    void 재생성_시각이_직전_완료보다_앞서면_직전_완료가_하한이다() {
        FolderReport cycle1 = FolderReport.start(FOLDER, 1, OCT_10).complete(OCT_20);
        FolderReport cycle2 = FolderReport.start(FOLDER, 2, OCT_20, OCT_13);

        assertThat(cycle2.windowFrom(List.of(cycle2, cycle1))).isEqualTo(OCT_20);
    }

    @Test
    void 두_번째_재생성_뒤에도_앞_회독의_창은_자기_스냅샷을_지킨다() {
        // 재생성#1(10-20) 뒤 시작한 2회독이 10-25 완료 → 재생성#2(10-28). 2회독 창은 여전히 10-20 부터
        FolderReport cycle1 = FolderReport.start(FOLDER, 1, OCT_10).complete(OCT_13);
        FolderReport cycle2 = FolderReport.start(FOLDER, 2, OCT_20, OCT_20).complete(OCT_25);
        FolderReport cycle3 = FolderReport.start(FOLDER, 3, OCT_28, OCT_28);
        List<FolderReport> history = List.of(cycle3, cycle2, cycle1);

        assertThat(cycle2.windowFrom(history)).isEqualTo(OCT_20);
        assertThat(cycle3.windowFrom(history)).isEqualTo(OCT_28);
    }

    @Test
    void 스냅샷은_완료_뒤_markRead에도_유지된다() {
        FolderReport cycle2 = FolderReport.start(FOLDER, 2, OCT_20, OCT_20).complete(OCT_25).markRead(OCT_28);

        assertThat(cycle2.getRegeneratedAt()).isEqualTo(OCT_20);
    }
}
