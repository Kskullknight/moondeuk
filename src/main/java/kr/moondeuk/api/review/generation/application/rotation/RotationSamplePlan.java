package kr.moondeuk.api.review.generation.application.rotation;

import java.util.List;
import java.util.TreeSet;
import java.util.stream.IntStream;

// 회전 판정 표본 — 렌더 없이 정한다. 문서 전체가 누운 스캔본은 앞뒤를 포함한 균등 표본이, 본문 사이의 가로 표·그림 쪽은 다수와 다른
// 가로세로 방향이 잡는다(2026-11-02~04 prod 1,586쪽 중 누운 쪽 10쪽). 쪽 번호는 1-base, 오름차순.
public record RotationSamplePlan(List<Integer> pages) {

    public RotationSamplePlan {
        pages = List.copyOf(pages);
    }

    // landscape 는 쪽 순서대로 뷰어에 보이는 모양이 가로인지. 가로·세로가 같은 수면 세로를 다수로 본다
    public static RotationSamplePlan of(List<Boolean> landscape, int sampleSize) {
        int pageCount = landscape.size();
        TreeSet<Integer> pages = new TreeSet<>(evenPages(pageCount, sampleSize));
        boolean landscapeMajority = landscape.stream().filter(Boolean::booleanValue).count() * 2 > pageCount;
        IntStream.rangeClosed(1, pageCount)
                .filter(page -> landscape.get(page - 1) != landscapeMajority)
                .forEach(pages::add);
        return new RotationSamplePlan(List.copyOf(pages));
    }

    private static List<Integer> evenPages(int pageCount, int sampleSize) {
        if (pageCount <= sampleSize) {
            return IntStream.rangeClosed(1, pageCount).boxed().toList();
        }
        if (sampleSize == 1) {
            return List.of(1);
        }
        return IntStream.range(0, sampleSize)
                .mapToObj(i -> 1 + (int) Math.round((double) i * (pageCount - 1) / (sampleSize - 1)))
                .toList();
    }
}
