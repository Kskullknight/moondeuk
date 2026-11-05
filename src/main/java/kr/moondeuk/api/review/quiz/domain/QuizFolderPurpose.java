package kr.moondeuk.api.review.quiz.domain;

// 폴더 용도(리그 v3). LEAGUE = 리그 문제집 — 개설자 소유지만 소유자 API(목록·상세·퀴즈·복습·시험·리포트)에서
// 없는 폴더처럼 다루고 복습 카드도 없다. 리그가 취소되면 NORMAL 로 바뀐다.
public enum QuizFolderPurpose {
    NORMAL,
    LEAGUE
}
