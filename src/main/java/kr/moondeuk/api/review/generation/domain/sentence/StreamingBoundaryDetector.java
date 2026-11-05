package kr.moondeuk.api.review.generation.domain.sentence;

import java.util.ArrayList;
import java.util.List;

// 스트리밍 경계 판정(DEV-693) — SegmentBoundaryDetector 의 백분위 모드와 달리 전역 통계를 쓰지 않아 문장이 도착하는
// 순서대로 판정할 수 있다. 문장 i 가 도착하면 경계 거리 d[i−1] 이 정해진다고 보고:
//   (선택) tau > 0 이고 d[i−1] > tau 면 열린 구간을 그 자리에서 닫는다.
//   열린 구간의 글자 수가 decideChars(판정 글자 수, ≥ maxChars) 를 넘으면 그 구간을 staged 의 재분할처럼 top-down 으로 쪼갠다 —
//   구간 안 최대 거리 경계(동률은 앞)에서 이등분을 반복해 모든 조각이 maxChars 이하가 되게 한 뒤, 마지막 조각만 열어 두고 나머지를 방출한다.
//   decideChars == maxChars(기본)면 "넘치는 순간 창 안 argmax 에서 끊는다" 와 같고, 더 크게 두면 더 넓은 문맥에서 경계를 고르는 대신 판정이 늦어진다.
// 방출된 세그먼트는 바로 넘기지 않고 하나를 보류한다(1단계 지연) — 다음 세그먼트가 min 미만이면 보류분에 붙일 수 있게.
// 문서 첫 세그먼트가 min 미만이면 다음 세그먼트 앞에 붙는다. 세그먼트 하나뿐이면 min 미만이어도 그대로다.
// 착수 가능 창(availableAt)은 다음 세그먼트가 방출된 창이라 지연은 최대 세그먼트 하나(≤ max 글자)다. 결정적이다.
public final class StreamingBoundaryDetector {

    private final int maxChars;
    private final int minChars;
    private final double tau;
    private final int decideChars;

    // tau ≤ 0 이면 고정 임계 컷을 쓰지 않는다. 판정 글자 수는 maxChars 와 같다
    public StreamingBoundaryDetector(int maxChars, int minChars, double tau) {
        this(maxChars, minChars, tau, maxChars);
    }

    public StreamingBoundaryDetector(int maxChars, int minChars, double tau, int decideChars) {
        if (minChars <= 0 || minChars > maxChars) {
            throw new IllegalArgumentException("0 < min ≤ max 이어야 합니다: min=" + minChars + ", max=" + maxChars);
        }
        if (decideChars < maxChars) {
            throw new IllegalArgumentException("판정 글자 수는 max 이상이어야 합니다: decide=" + decideChars + ", max=" + maxChars);
        }
        this.maxChars = maxChars;
        this.minChars = minChars;
        this.tau = tau;
        this.decideChars = decideChars;
    }

    // chars: 문장 글자 수, distances: 문장 i|i+1 경계 거리(n−1 개), arrivals: 문장이 도착한 창 번호(n 개, 비감소)
    public StreamingPlan detect(List<Integer> chars, double[] distances, List<Integer> arrivals) {
        int n = chars.size();
        if (distances.length != Math.max(0, n - 1)) {
            throw new IllegalArgumentException("거리 수는 문장 수 − 1 이어야 함: " + distances.length + " vs " + (n - 1));
        }
        if (arrivals.size() != n) {
            throw new IllegalArgumentException("도착 창 수는 문장 수와 같아야 함: " + arrivals.size() + " vs " + n);
        }
        Run run = new Run(chars);
        if (n == 0) {
            return run.plan();
        }
        int start = 0;
        int acc = 0;
        for (int i = 0; i < n; i++) {
            int window = arrivals.get(i);
            if (tau > 0 && i > start && distances[i - 1] > tau) {
                run.tauCuts.add(i - 1);
                run.tauCutDecidedAt.add(i);
                run.emit(start, i, window);
                start = i;
                acc = 0;
            }
            acc += chars.get(i);
            if (acc > decideChars) {
                start = run.resolve(start, i + 1, distances, window, true);
                acc = sum(chars, start, i + 1);
            }
        }
        int last = arrivals.get(n - 1);
        run.resolve(start, n, distances, last, false);
        run.flush(last);
        return run.plan();
    }

    // 방출·보류·착수를 묶은 작업 상태 — detect 호출마다 새로 만든다
    private final class Run {
        private final List<Integer> chars;
        private final List<Integer> tauCuts = new ArrayList<>();
        private final List<Integer> tauCutDecidedAt = new ArrayList<>();
        private final List<Integer> maxCuts = new ArrayList<>();
        private final List<Integer> maxCutDecidedAt = new ArrayList<>();
        private final List<Integer> mergedCuts = new ArrayList<>();
        private final List<int[]> segments = new ArrayList<>();
        private final List<Integer> emittedAt = new ArrayList<>();
        private final List<Integer> availableAt = new ArrayList<>();
        private int[] pending;
        private int pendingEmittedAt;

        private Run(List<Integer> chars) {
            this.chars = chars;
        }

        // 열린 구간 [start, end) 를 maxChars 이하 조각으로 top-down 이등분(구간 안 최대 거리, 동률은 앞)한 뒤 순서대로 방출한다.
        // keepLast 면 마지막 조각은 방출하지 않고 열어 둔다 — 그 시작을 돌려준다. 컷은 문장 end−1 도착에 결정된 것으로 기록
        private int resolve(int start, int end, double[] distances, int window, boolean keepLast) {
            List<int[]> pieces = new ArrayList<>();
            java.util.Deque<int[]> work = new java.util.ArrayDeque<>();
            work.push(new int[]{start, end});
            List<Integer> cuts = new ArrayList<>();
            while (!work.isEmpty()) {
                int[] seg = work.pop();
                if (sum(chars, seg[0], seg[1]) <= maxChars || seg[1] - seg[0] < 2) {
                    pieces.add(seg);
                    continue;
                }
                int cut = argmax(distances, seg[0], seg[1] - 1);
                cuts.add(cut);
                work.push(new int[]{cut + 1, seg[1]});
                work.push(new int[]{seg[0], cut + 1});
            }
            pieces.sort(java.util.Comparator.comparingInt(p -> p[0]));
            cuts.sort(Integer::compare);
            for (int cut : cuts) {
                maxCuts.add(cut);
                maxCutDecidedAt.add(end - 1);
            }
            int emitCount = keepLast ? pieces.size() - 1 : pieces.size();
            for (int k = 0; k < emitCount; k++) {
                emit(pieces.get(k)[0], pieces.get(k)[1], window);
            }
            return keepLast ? pieces.get(pieces.size() - 1)[0] : end;
        }

        private void emit(int start, int end, int window) {
            int[] seg = {start, end};
            boolean small = sum(chars, start, end) < minChars;
            if (small && pending != null) {
                mergedCuts.add(start - 1);
                pending = new int[]{pending[0], end};
                pendingEmittedAt = window;
                return;
            }
            if (pending != null) {
                if (sum(chars, pending[0], pending[1]) < minChars) {
                    mergedCuts.add(start - 1);
                    pending = new int[]{pending[0], end};
                    pendingEmittedAt = window;
                    return;
                }
                dispatch(pending, pendingEmittedAt, window);
            }
            pending = seg;
            pendingEmittedAt = window;
        }

        private void flush(int window) {
            if (pending != null) {
                dispatch(pending, pendingEmittedAt, window);
                pending = null;
            }
        }

        private void dispatch(int[] seg, int emitted, int window) {
            segments.add(seg);
            emittedAt.add(emitted);
            availableAt.add(window);
        }

        private StreamingPlan plan() {
            List<Integer> finalCuts = new ArrayList<>();
            List<Integer> oversized = new ArrayList<>();
            for (int k = 0; k < segments.size(); k++) {
                int[] seg = segments.get(k);
                if (k > 0) {
                    finalCuts.add(seg[0] - 1);
                }
                if (sum(chars, seg[0], seg[1]) > maxChars) {
                    oversized.add(k);
                }
            }
            return new StreamingPlan(List.copyOf(segments), List.copyOf(tauCuts), List.copyOf(tauCutDecidedAt),
                    List.copyOf(maxCuts), List.copyOf(maxCutDecidedAt), List.copyOf(mergedCuts), finalCuts,
                    List.copyOf(emittedAt), List.copyOf(availableAt), oversized);
        }
    }

    // [from, to) 범위의 최대 거리 인덱스 — 동률은 낮은 인덱스
    private static int argmax(double[] distances, int from, int to) {
        int best = from;
        for (int i = from + 1; i < to; i++) {
            if (distances[i] > distances[best]) {
                best = i;
            }
        }
        return best;
    }

    private static int sum(List<Integer> chars, int from, int to) {
        int total = 0;
        for (int i = from; i < to; i++) {
            total += chars.get(i);
        }
        return total;
    }
}
