package kr.moondeuk.api.review.workbench.domain;

import kr.moondeuk.api.review.generation.domain.VectorMath;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.stream.IntStream;

// 원문 인접 임베딩 거리 기반 세그먼트 경계 판정 (DEV-442, semantic chunking — TextTiling 계보).
// 요약(Refine)을 거치지 않고 원문 청크끼리 비교하므로 LLM 호출이 없고 전량 병렬·결정적이다.
//
// 임계는 percentile이 아니라 목표 세그먼트 크기(targetChars)에서 역산한다: k = ceil(총자수/target) 세그먼트가 되도록
// 거리 상위 k−1개를 컷으로 고른다. percentile은 세그먼트 수가 청크 수에만 종속돼 작은 문서에서 경계가 0개가 된다.
// 크기 보정: max 초과 세그먼트는 내부 최대 거리에서 재분할(청크 하나면 기록만), min 미만 세그먼트는 경계 거리가 작은
// 이웃에 병합(동률·끝단은 왼쪽). 병합이 max를 넘겨도 허용한다 — 두 패스가 서로를 되돌리지 않아 종료가 보장된다.
public final class SegmentBoundaryDetector {

    private final int targetChars;
    private final int maxChars;
    private final int minChars;

    public SegmentBoundaryDetector(int targetChars, int maxChars, int minChars) {
        if (minChars <= 0 || minChars > targetChars || targetChars > maxChars) {
            throw new IllegalArgumentException("0 < min ≤ target ≤ max 이어야 합니다: min=" + minChars
                    + ", target=" + targetChars + ", max=" + maxChars);
        }
        this.targetChars = targetChars;
        this.maxChars = maxChars;
        this.minChars = minChars;
    }

    public BoundaryPlan detect(List<Integer> chunkChars, List<float[]> embeddings) {
        if (chunkChars.size() != embeddings.size()) {
            throw new IllegalArgumentException("청크 수와 임베딩 수가 다름: " + chunkChars.size() + " vs " + embeddings.size());
        }
        int n = chunkChars.size();
        if (n == 0) {
            return new BoundaryPlan(List.of(), new double[0], List.of(), List.of(), 0, 0, List.of());
        }
        double[] distances = new double[n - 1];
        for (int i = 0; i < n - 1; i++) {
            distances[i] = 1 - VectorMath.cosine(embeddings.get(i), embeddings.get(i + 1));
        }
        return detectWithDistances(chunkChars, distances);
    }

    // 경계 거리를 밖에서 계산해 넘기는 변형 — 개념 실험의 창 평균 거리(WindowDistances, TextTiling 식)처럼 인접 쌍이 아닌
    // 신호로 판정할 때 쓴다. distances 길이는 단위 수 − 1
    public BoundaryPlan detectWithDistances(List<Integer> chunkChars, double[] distances) {
        int n = chunkChars.size();
        if (n == 0) {
            return new BoundaryPlan(List.of(), new double[0], List.of(), List.of(), 0, 0, List.of());
        }
        if (distances.length != n - 1) {
            throw new IllegalArgumentException("거리 수는 단위 수 − 1 이어야 함: " + distances.length + " vs " + (n - 1));
        }

        List<Integer> initialCuts = chooseCuts(chunkChars, distances);
        List<int[]> segments = split(n, initialCuts);
        List<Integer> oversized = resplitOversized(segments, chunkChars, distances);
        mergeUndersized(segments, chunkChars, distances);

        List<Integer> finalCuts = segments.stream().skip(1).map(s -> s[0] - 1).toList();
        return new BoundaryPlan(List.copyOf(segments), distances, initialCuts, finalCuts,
                median(distances), mad(distances), oversized);
    }

    // 목표 세그먼트 수 k를 문서 크기에서 역산하고 거리 상위 k−1개를 고른다. 동률은 낮은 인덱스 우선(결정적).
    private List<Integer> chooseCuts(List<Integer> chunkChars, double[] distances) {
        int totalChars = chunkChars.stream().mapToInt(Integer::intValue).sum();
        int k = Math.max(1, Math.min(chunkChars.size(), ceilDiv(totalChars, targetChars)));
        return IntStream.range(0, distances.length).boxed()
                .sorted(Comparator.<Integer>comparingDouble(i -> -distances[i]).thenComparingInt(i -> i))
                .limit(k - 1)
                .sorted()
                .toList();
    }

    private static List<int[]> split(int n, List<Integer> cuts) {
        List<int[]> segments = new ArrayList<>();
        int start = 0;
        for (int cut : cuts) {
            segments.add(new int[]{start, cut + 1});
            start = cut + 1;
        }
        segments.add(new int[]{start, n});
        return segments;
    }

    // 워크리스트 — 자를 때마다 두 조각 모두 청크 수가 줄어 반드시 끝난다
    private List<Integer> resplitOversized(List<int[]> segments, List<Integer> chunkChars, double[] distances) {
        List<int[]> result = new ArrayList<>();
        Deque<int[]> work = new ArrayDeque<>(segments);
        List<int[]> unsplittable = new ArrayList<>();
        while (!work.isEmpty()) {
            int[] segment = work.pollFirst();
            if (chars(segment, chunkChars) <= maxChars || segment[1] - segment[0] < 2) {
                if (chars(segment, chunkChars) > maxChars) {
                    unsplittable.add(segment);
                }
                result.add(segment);
                continue;
            }
            int cut = argmax(distances, segment[0], segment[1] - 1);
            // 왼쪽 조각을 먼저 처리해 출력 순서가 유지되도록 앞에 넣는다
            work.addFirst(new int[]{cut + 1, segment[1]});
            work.addFirst(new int[]{segment[0], cut + 1});
        }
        result.sort(Comparator.comparingInt(s -> s[0]));
        segments.clear();
        segments.addAll(result);
        return unsplittable.stream().map(segments::indexOf).sorted().toList();
    }

    // 세그먼트 수가 줄기만 하므로 반드시 끝난다
    private void mergeUndersized(List<int[]> segments, List<Integer> chunkChars, double[] distances) {
        boolean changed = true;
        while (changed && segments.size() > 1) {
            changed = false;
            for (int i = 0; i < segments.size(); i++) {
                if (chars(segments.get(i), chunkChars) >= minChars) {
                    continue;
                }
                int target = mergeTarget(segments, i, distances);
                int left = Math.min(i, target);
                int right = Math.max(i, target);
                int[] merged = {segments.get(left)[0], segments.get(right)[1]};
                segments.remove(right);
                segments.set(left, merged);
                changed = true;
                break;
            }
        }
    }

    // 경계 거리가 작은(더 비슷한) 이웃. 동률이면 왼쪽. 끝단은 유일한 이웃.
    private static int mergeTarget(List<int[]> segments, int i, double[] distances) {
        if (i == 0) {
            return 1;
        }
        if (i == segments.size() - 1) {
            return i - 1;
        }
        double leftDistance = distances[segments.get(i)[0] - 1];
        double rightDistance = distances[segments.get(i)[1] - 1];
        return rightDistance < leftDistance ? i + 1 : i - 1;
    }

    private static int chars(int[] segment, List<Integer> chunkChars) {
        int sum = 0;
        for (int i = segment[0]; i < segment[1]; i++) {
            sum += chunkChars.get(i);
        }
        return sum;
    }

    // [from, to) 범위에서 최대 거리 인덱스 — 동률은 낮은 인덱스
    private static int argmax(double[] distances, int from, int to) {
        int best = from;
        for (int i = from + 1; i < to; i++) {
            if (distances[i] > distances[best]) {
                best = i;
            }
        }
        return best;
    }

    private static double median(double[] values) {
        if (values.length == 0) {
            return 0;
        }
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int mid = sorted.length / 2;
        return sorted.length % 2 == 0 ? (sorted[mid - 1] + sorted[mid]) / 2 : sorted[mid];
    }

    private static double mad(double[] values) {
        if (values.length == 0) {
            return 0;
        }
        double median = median(values);
        double[] deviations = new double[values.length];
        for (int i = 0; i < values.length; i++) {
            deviations[i] = Math.abs(values[i] - median);
        }
        return median(deviations);
    }

    private static int ceilDiv(int amount, int divisor) {
        return (amount + divisor - 1) / divisor;
    }
}
