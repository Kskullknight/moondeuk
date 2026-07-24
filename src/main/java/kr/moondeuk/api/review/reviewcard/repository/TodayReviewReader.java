package kr.moondeuk.api.review.reviewcard.repository;

import java.time.Instant;
import java.util.List;

// 회원의 복습 카드 중 due가 [start, end) 창에 드는 것을 due 오름차순으로 조회한다.
// 활성 퀴즈이면서 살아있는(활성·미삭제) 폴더에 속한 카드만 대상.
public interface TodayReviewReader {

    List<TodayReviewRow> findDueBetween(String memberId, Instant startInclusive, Instant endExclusive);

    // 회원 카드 중 지정 폴더들에 속하고 due가 지난(now 이하) 것을 due 오름차순으로 조회한다.
    // 폴더 복습(UC-14): today와 달리 연체 포함, 상한 없음.
    List<TodayReviewRow> findDueInFolders(String memberId, List<String> folderIds, Instant nowInclusive);
}
