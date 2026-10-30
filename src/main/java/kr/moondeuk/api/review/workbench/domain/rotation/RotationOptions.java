package kr.moondeuk.api.review.workbench.domain.rotation;

import java.util.List;
import java.util.Set;

// 회전 판정 실행 옵션 — 모드, 쪽 범위(1-base, 양끝 포함, 최대 MAX_PAGES 쪽), 원본 보정각, 렌더 장변 px, 이미지 detail, 판정 방식,
// 자동 보정 문턱. null 은 기본값(of), 범위 위반은 IllegalArgumentException(400). pageTo 가 문서 쪽수를 넘으면 실행 때 문서 끝으로 줄인다.
// EVALUATE: 시험 회전을 입혀 정답률을 잰다(baseRotation·methods 사용). CORRECT: 원본 쪽마다 4방향 비교 1회로 판정해 고른 칸의
// 확률이 threshold 이상이면 그 각도만큼 돌린 보정 PDF 를 만든다(baseRotation·methods 무시).
public record RotationOptions(
        RotationMode mode,
        int pageFrom,
        int pageTo,
        int baseRotation,
        int longEdgePx,
        String detail,
        List<RotationMethod> methods,
        double threshold
) {

    public enum RotationMode { EVALUATE, CORRECT }

    public static final int MAX_PAGES = 40;
    public static final int DEFAULT_PAGE_TO = 10;
    public static final int DEFAULT_LONG_EDGE_PX = 1024;
    public static final String DEFAULT_DETAIL = "high";
    public static final double DEFAULT_THRESHOLD = 0.7;
    private static final Set<String> DETAILS = Set.of("low", "high", "auto");

    public RotationOptions {
        if (mode == null) {
            mode = RotationMode.EVALUATE;
        }
        if (pageFrom < 1 || pageTo < pageFrom) {
            throw new IllegalArgumentException("쪽 범위는 1 이상이고 pageFrom ≤ pageTo: " + pageFrom + "~" + pageTo);
        }
        if (pageTo - pageFrom + 1 > MAX_PAGES) {
            throw new IllegalArgumentException("한 번에 최대 " + MAX_PAGES + "쪽: " + pageFrom + "~" + pageTo);
        }
        if (!RotationMethod.ANGLES.contains(baseRotation)) {
            throw new IllegalArgumentException("baseRotation 은 0·90·180·270: " + baseRotation);
        }
        if (longEdgePx < 128 || longEdgePx > 2048) {
            throw new IllegalArgumentException("longEdgePx 는 128~2048: " + longEdgePx);
        }
        if (!DETAILS.contains(detail)) {
            throw new IllegalArgumentException("detail 은 low·high·auto: " + detail);
        }
        if (methods == null || methods.isEmpty()) {
            throw new IllegalArgumentException("methods 는 하나 이상");
        }
        methods = methods.stream().distinct().toList();
        if (threshold < 0 || threshold > 1) {
            throw new IllegalArgumentException("threshold 는 0~1: " + threshold);
        }
    }

    public static RotationOptions defaults() {
        return of(null, null, null, null, null, null, null, null);
    }

    public static RotationOptions of(RotationMode mode, Integer pageFrom, Integer pageTo, Integer baseRotation,
                                     Integer longEdgePx, String detail, List<RotationMethod> methods,
                                     Double threshold) {
        return new RotationOptions(
                mode == null ? RotationMode.EVALUATE : mode,
                pageFrom == null ? 1 : pageFrom,
                pageTo == null ? DEFAULT_PAGE_TO : pageTo,
                baseRotation == null ? 0 : baseRotation,
                longEdgePx == null ? DEFAULT_LONG_EDGE_PX : longEdgePx,
                detail == null || detail.isBlank() ? DEFAULT_DETAIL : detail.strip(),
                methods == null || methods.isEmpty() ? List.of(RotationMethod.values()) : methods,
                threshold == null ? DEFAULT_THRESHOLD : threshold);
    }

    // 보정 모드는 쪽당 판정 1회
    public int plannedTrials(int pages) {
        return mode == RotationMode.CORRECT ? pages : pages * methods.size() * RotationMethod.VARIANTS;
    }
}
