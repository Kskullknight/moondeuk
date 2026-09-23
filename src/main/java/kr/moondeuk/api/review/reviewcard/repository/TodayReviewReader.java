package kr.moondeuk.api.review.reviewcard.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

// 회원의 복습 카드를 due 오름차순으로 조회한다.
// 활성 퀴즈이면서 살아있는(활성·미삭제) 폴더에 속한 카드만 대상.
public interface TodayReviewReader {

    // due < end 인 카드(연체 포함) — 오늘의 복습·잠금화면 큐용(DEV-254)
    List<TodayReviewRow> findDueBefore(String memberId, Instant endExclusive);

    // 회원 카드 중 지정 폴더들에 속하고 due가 지난(now 이하) 것을 due 오름차순으로 조회한다.
    // 폴더 복습(UC-14): today와 달리 연체 포함, 상한 없음.
    List<TodayReviewRow> findDueInFolders(String memberId, List<String> folderIds, Instant nowInclusive);

    // 반복 모드 연습 큐 1단계(2026-09-23 최종 리뷰) — due 와 무관하게 회원의 활성 카드 id 전부.
    // 서비스가 섞고 limit 만큼 자른 뒤 findActiveByQuizIds 로 그 id 들만 보강한다(전체 보강 회피).
    List<String> findActiveQuizIds(String memberId);

    // 반복 모드 연습 큐 2단계 — 1단계가 넘긴 id 들만 보기·정답 횟수까지 채워 돌려준다. 순서는 보장하지 않는다.
    List<TodayReviewRow> findActiveByQuizIds(String memberId, Collection<String> quizIds);
}
