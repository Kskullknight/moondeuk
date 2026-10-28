package kr.moondeuk.api.shared.diagnostics;

/**
 * {@link HeapHistogramScheduler} 가 Full GC 직후 잰 Old Gen 사용량(MB)을 받는 훅.
 * 히스토그램이 이미 Full GC 를 돌려 정확한 "살아남은 양"을 쥐고 있는 시점이라, 힙 덤프 같은 후속 진단의 트리거로 쓴다.
 * 스케줄러 스레드에서 동기 호출되므로 구현은 예외를 던지지 않아야 한다(던지면 스케줄러가 삼키고 로그만 남긴다).
 */
@FunctionalInterface
public interface OldGenAfterGcListener {

    /** @param oldGenAfterGcMb Full GC 직후 Old Gen 사용량(MB). 풀을 못 찾으면 -1. */
    void onOldGenAfterGc(long oldGenAfterGcMb);
}
