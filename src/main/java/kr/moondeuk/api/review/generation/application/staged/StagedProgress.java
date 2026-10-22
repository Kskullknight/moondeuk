package kr.moondeuk.api.review.generation.application.staged;

import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

// 단계 파이프라인 파일 하나의 진행률(0–100, DEV-655) — 시간 추정 없이 끝난 작업 수의 비율만 쓴다.
//  전사 형식(pdf·ppt·doc·docx): 창 자르기 5 → 창 전사 5–45(완료 창 / W) → 청킹 50 → 청크 스텝 50–100(완료 스텝 / 3C)
//  원문 형식(md·txt·노션): 같은 구간 — 원문을 받으면 읽기 단계 끝 45 → 청킹 50 → 청크 스텝 50–100.
//  형식과 무관하게 잡 진행률 47 미만=읽는 중·47–94=문제 생성·95=저장으로 읽히게 맞췄다(앱이 퍼센트로 단계를 유추한다)
// 청크 하나는 개념·생성·필터 3스텝이고, SKIPPED·FAILED 청크는 남은 스텝을 한꺼번에 보고한다. 쪽별 재전사는 개수를 몰라 신호가 없다(45 에서 대기).
// 구간 경계는 Langfuse 단계별 실측 전 임시값. 순서 위반·초과 신호는 예외 없이 상한에서 멈춘다 — 진행률이 생성을 실패시키지 않는다.
// 창·청크가 병렬로 끝나므로 계산은 잠금 안에서, 리스너 호출은 잠금 밖에서 한다(받는 쪽이 max 로 순서를 흡수한다).
public class StagedProgress {

    public static final StagedProgress NONE = new StagedProgress(percent -> { }) {
        @Override
        public void prepared() { }

        @Override
        public void windowsSliced(int windows) { }

        @Override
        public void windowTranscribed() { }

        @Override
        public void chunked(int chunks) { }

        @Override
        public void stepsDone(double steps) { }
    };

    private static final int PREPARED = 5;
    private static final int TRANSCRIBED = 45;
    private static final int CHUNKED = 50;
    private static final int STEPS_PER_CHUNK = 3;

    private final IntConsumer listener;
    private boolean transcribes;
    private int windows;
    private int windowsDone;
    private int chunkStart = -1;
    private int steps;
    // 생성·필터가 개념 묶음마다 병렬로 돌아 묶음 하나가 1/묶음 수 스텝을 알린다(DEV-630) — 분수 누적
    private double stepsDone;
    private int percent;

    public StagedProgress(IntConsumer listener) {
        this.listener = listener;
    }

    // 원문 형식은 전사가 없으므로 받는 즉시 읽기 단계를 끝낸 것으로 친다(전사 형식과 같은 구간)
    public void prepared() {
        report(() -> TRANSCRIBED);
    }

    public void windowsSliced(int windows) {
        report(() -> {
            transcribes = true;
            this.windows = Math.max(windows, 1);
            return PREPARED;
        });
    }

    public void windowTranscribed() {
        report(() -> {
            if (!transcribes) {
                return percent;
            }
            windowsDone = Math.min(windowsDone + 1, windows);
            return PREPARED + (TRANSCRIBED - PREPARED) * windowsDone / windows;
        });
    }

    public void chunked(int chunks) {
        report(() -> {
            chunkStart = CHUNKED;
            steps = Math.max(chunks, 1) * STEPS_PER_CHUNK;
            return chunkStart;
        });
    }

    public void stepsDone(double count) {
        report(() -> {
            if (chunkStart < 0) {
                return percent;
            }
            stepsDone = Math.min(stepsDone + count, steps);
            return chunkStart + (int) Math.floor((100 - chunkStart) * stepsDone / steps + 1e-9);
        });
    }

    public synchronized int percent() {
        return percent;
    }

    private void report(IntSupplier next) {
        int raised;
        synchronized (this) {
            int value = next.getAsInt();
            if (value <= percent) {
                return;
            }
            percent = value;
            raised = value;
        }
        listener.accept(raised);
    }
}
