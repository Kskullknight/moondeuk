package kr.moondeuk.api.review.quiz.domain;

// 폴더 진척도 정의(DEV-412): "일주일 뒤에도 90% 이상의 확률로 기억나는 상태(S ≥ 7)에
// 도달한 적 있는 퀴즈"의 부분 점수 평균 — progress = Σ min(max_stability / 7, 1) / quizCount.
//
// FSRS 에서 S(stability)의 정의가 "R 이 0.9 로 떨어지는 데 걸리는 일수"라 R(7,S) ≥ 0.9 ⟺ S ≥ 7 이고,
// requestRetention = 0.9 라 I(S) = S 이므로 "다음 복습 간격이 일주일 이상 벌어진 카드"와 같은 말이다.
// max_stability(역대 최고값) 기준이라 AGAIN 으로 현재 S 가 깎여도 진척도는 내려가지 않는다(단조 증가).
public final class FolderProgress {

    // 100% 기준 목표 stability(일). 시뮬레이션 근거는 설계 문서
    // (moondeuk-android/docs/superpowers/specs/2026-08-10-mcq-review-two-stage-design.md) —
    // 실사용 정답률이 쌓이면 이 값만 조정하면 된다(클라이언트는 서버 계산값을 받으므로 배포 무관).
    public static final double TARGET_STABILITY_DAYS = 7.0;

    private FolderProgress() {
    }
}
