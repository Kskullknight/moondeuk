package kr.moondeuk.api.review.quiz.application.dto;

import java.time.Instant;

// 폴더의 회독 진척(DEV-682) — 계산 규칙은 회독 완료 판정과 같고 구현은 리포트 모듈(FolderCycleProgressService)에 있다.
public record FolderCycleProgress(int cycleNo, int cycleSolvedCount, Instant lastSolvedAt) {

    public static final FolderCycleProgress NOT_STARTED = new FolderCycleProgress(1, 0, null);
}
