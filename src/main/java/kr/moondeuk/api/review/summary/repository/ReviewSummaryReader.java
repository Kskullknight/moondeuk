package kr.moondeuk.api.review.summary.repository;

import java.time.Instant;
import java.util.List;

// 홈 요약(DEV-421)용 읽기 모델 — 오늘 카운트·주간 수행·스트릭 산출에 필요한 최소 데이터만 읽는다.
public interface ReviewSummaryReader {

    // 회원의 due 카드 퀴즈 id — 오늘의 복습 큐와 같은 활성 필터(활성 퀴즈, 살아있는 폴더), due < end
    List<String> dueQuizIds(String memberId, Instant endExclusive);

    // since 이후 채점된 퀴즈 id(distinct) — 이미 한 일의 기록이므로 삭제·비활성 퀴즈도 포함한다
    List<String> reviewedQuizIds(String memberId, Instant sinceInclusive);

    // since 이후 채점 시각 — 주간 수행·스트릭 계산용. 삭제·비활성 퀴즈 포함
    List<Instant> reviewedAt(String memberId, Instant sinceInclusive);
}
