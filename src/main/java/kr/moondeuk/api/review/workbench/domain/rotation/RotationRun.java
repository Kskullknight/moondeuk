package kr.moondeuk.api.review.workbench.domain.rotation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

// 회전 판정 실행 1건 — 불변. 렌더가 끝나면 pages·plannedTrials 가 채워지고, 판정이 끝날 때마다 trials(EVALUATE) 또는
// corrections(CORRECT)에 하나씩 더해진다(레지스트리가 원자 교체해 병렬 판정이 서로를 덮지 않는다). trials 는 (쪽, 방식, variant),
// corrections 는 쪽 순으로 정렬해 둔다. 요약(summary·correctionSummary)은 저장하지 않고 조회 때 계산한다.
public record RotationRun(
        String runId,
        String memberId,
        String fileId,
        String label,
        Settings settings,
        RotationStatus status,
        Integer pageCount,
        List<PageInfo> pages,
        int plannedTrials,
        List<Trial> trials,
        List<PageCorrection> corrections,
        Instant createdAt,
        Instant finishedAt,
        String error,
        String persistError
) {

    public enum RotationStatus { RUNNING, COMPLETED, FAILED }

    private static final Comparator<Trial> TRIAL_ORDER = Comparator.comparingInt(Trial::page)
            .thenComparing(Trial::method)
            .thenComparingInt(Trial::variant);

    public record Settings(RotationOptions options, String model, RotationPrompts prompts) {
    }

    // 렌더한 쪽 하나 — pdfRotate 는 PDF 페이지의 /Rotate(렌더에 이미 반영됨), width·height 는 판정에 보낸 원본 이미지 px,
    // preview 는 화면 확인용 작은 JPEG data URL(원본 방향 — 화면이 시험별 회전을 CSS 로 입힌다)
    public record PageInfo(int page, int pdfRotate, int width, int height, String preview) {
    }

    public record Probability(String value, double probability) {
    }

    // 판정 시험 1건. appliedRotation 은 ABSOLUTE 에서 원본을 돌린 각도, cellRotations 는 COMPARE 에서 A~D 칸별 원본 회전각.
    // choice 가 null 이면 거절(refusal) 또는 호출 실패(error). correct 는 choice == expected
    public record Trial(
            RotationMethod method,
            int page,
            int variant,
            Integer appliedRotation,
            List<Integer> cellRotations,
            String expected,
            String choice,
            boolean correct,
            List<Probability> probabilities,
            Double confidence,
            String refusal,
            String error,
            long inputTokens,
            long durationMs
    ) {

        public Trial {
            cellRotations = cellRotations == null ? List.of() : List.copyOf(cellRotations);
            probabilities = probabilities == null ? List.of() : List.copyOf(probabilities);
        }

        public boolean answered() {
            return choice != null;
        }

        // 고른 선택지의 확률 — 응답이 없으면 0
        public double chosenProbability() {
            return probabilities.stream()
                    .filter(p -> p.value().equals(choice))
                    .mapToDouble(Probability::probability)
                    .findFirst()
                    .orElse(0.0);
        }
    }

    // 자동 보정 쪽 하나 — 4방향 비교로 고른 칸의 원본 회전각이 angle(시계 보정각, unreadable·거절·오류면 null).
    // 칸 배치는 쪽마다 다르다(원본 0° 칸 = page % 4 — RotationMethod.cellRotations(0, page % 4)).
    // applied 는 실제로 돌렸는지(고른 칸 확률 ≥ 문턱, angle ≠ 0), pdfRotate 는 보정 PDF 에 들어간 /Rotate(원본 /Rotate + 적용 각도)
    public record PageCorrection(
            int page,
            String choice,
            Integer angle,
            double probability,
            Double confidence,
            List<Probability> probabilities,
            boolean applied,
            int pdfRotate,
            String refusal,
            String error,
            long inputTokens,
            long durationMs
    ) {

        public PageCorrection {
            probabilities = probabilities == null ? List.of() : List.copyOf(probabilities);
        }

        public int appliedAngle() {
            return applied && angle != null ? angle : 0;
        }
    }

    // pages = 판정한 쪽 수, rotated = 실제로 돌린 쪽, belowThreshold = 0 이 아닌 각도를 골랐지만 문턱 미달로 둔 쪽,
    // undecided = unreadable·거절·오류
    public record CorrectionSummary(int pages, int rotated, int upright, int belowThreshold, int undecided,
                                    long inputTokens) {
    }

    public RotationRun {
        pages = pages == null ? List.of() : List.copyOf(pages);
        trials = trials == null ? List.of() : List.copyOf(trials);
        corrections = corrections == null ? List.of() : List.copyOf(corrections);
    }

    public static RotationRun start(String runId, String memberId, String fileId, String label, Settings settings,
                                    Instant now) {
        return new RotationRun(runId, memberId, fileId, label, settings, RotationStatus.RUNNING, null, List.of(), 0,
                List.of(), List.of(), now, null, null, null);
    }

    public RotationRun withPages(int pageCount, List<PageInfo> pages, int plannedTrials) {
        return new RotationRun(runId, memberId, fileId, label, settings, status, pageCount, pages, plannedTrials,
                trials, corrections, createdAt, finishedAt, error, persistError);
    }

    public RotationRun withTrial(Trial trial) {
        List<Trial> next = new ArrayList<>(trials);
        next.add(trial);
        next.sort(TRIAL_ORDER);
        return new RotationRun(runId, memberId, fileId, label, settings, status, pageCount, pages, plannedTrials,
                next, corrections, createdAt, finishedAt, error, persistError);
    }

    public RotationRun withCorrection(PageCorrection correction) {
        List<PageCorrection> next = new ArrayList<>(corrections);
        next.add(correction);
        next.sort(Comparator.comparingInt(PageCorrection::page));
        return new RotationRun(runId, memberId, fileId, label, settings, status, pageCount, pages, plannedTrials,
                trials, next, createdAt, finishedAt, error, persistError);
    }

    public int doneTrials() {
        return trials.size() + corrections.size();
    }

    public RotationRun completed(Instant now) {
        return new RotationRun(runId, memberId, fileId, label, settings, RotationStatus.COMPLETED, pageCount, pages,
                plannedTrials, trials, corrections, createdAt, now, error, persistError);
    }

    public RotationRun failed(String error, Instant now) {
        return new RotationRun(runId, memberId, fileId, label, settings, RotationStatus.FAILED, pageCount, pages,
                plannedTrials, trials, corrections, createdAt, now, error, persistError);
    }

    public RotationRun withPersistError(String persistError) {
        return new RotationRun(runId, memberId, fileId, label, settings, status, pageCount, pages, plannedTrials,
                trials, corrections, createdAt, finishedAt, error, persistError);
    }

    public boolean isOwnedBy(String memberId) {
        return this.memberId != null && this.memberId.equals(memberId);
    }

    public boolean isCorrection() {
        return settings.options().mode() == RotationOptions.RotationMode.CORRECT;
    }

    public CorrectionSummary correctionSummary() {
        if (!isCorrection()) {
            return null;
        }
        int rotated = 0;
        int upright = 0;
        int below = 0;
        int undecided = 0;
        long tokens = 0;
        for (PageCorrection c : corrections) {
            tokens += c.inputTokens();
            if (c.angle() == null) {
                undecided++;
            } else if (c.applied()) {
                rotated++;
            } else if (c.angle() == 0) {
                upright++;
            } else {
                below++;
            }
        }
        return new CorrectionSummary(corrections.size(), rotated, upright, below, undecided, tokens);
    }

    public List<RotationSummary> summary() {
        if (isCorrection()) {
            return List.of();
        }
        return settings.options().methods().stream()
                .map(method -> RotationSummary.of(method, trials.stream().filter(t -> t.method() == method).toList()))
                .toList();
    }
}
