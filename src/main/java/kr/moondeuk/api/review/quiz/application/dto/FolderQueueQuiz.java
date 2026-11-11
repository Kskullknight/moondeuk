package kr.moondeuk.api.review.quiz.application.dto;

import kr.moondeuk.api.review.quiz.domain.SourceType;

import java.util.List;

// 폴더 큐(DEV-648) 한 건 — 잠금화면 기본 큐에 넣을 퀴즈.
// FSRS 를 쓰지 않으므로 due·정답 횟수가 없다. 문제는 항상 객관식이라 choices 로 출제한다.
// source* 는 출처 미기록 퀴즈(V18 이전 복수 소스 폴더)면 null(DEV-373).
// sourceFileId 는 회독 순환 큐의 파일 그룹핑 키(DEV-649) — sourceName 은 동명 충돌이 있다.
// solvedInCycle 은 이번 회독에 1회 이상 풀었는가(cycleSolvedCount 와 같은 창) — 클라 이어풀기 복원용.
public record FolderQueueQuiz(String quizId, String question, String answer,
                              String sourceFileId, String sourceName, SourceType sourceType, boolean example,
                              List<String> choices, boolean solvedInCycle) {
}
