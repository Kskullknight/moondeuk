package kr.moondeuk.api.review.quiz.application;

import kr.moondeuk.api.review.quiz.application.dto.FolderCycleProgress;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

// 폴더별 회독 진척 읽기 포트(DEV-682) — 회독 규칙을 가진 리포트 모듈이 구현한다(quiz → report 의존을 만들지 않는다).
public interface FolderCycleProgressReader {

    /** 요청한 모든 폴더의 진척 — 한 번에 읽어 목록 조회의 N+1 을 피한다. */
    Map<String, FolderCycleProgress> progressOf(Collection<String> folderIds);

    /** 폴더 한 곳에서 이번 회독에 1회 이상 회독 풀이한 (삭제 안 된) 퀴즈 id — cycleSolvedCount 와 같은 창·같은 기준.
     *  기본 구현은 "없음" — 진척을 안 쓰는 테스트 페이크(람다)가 포트를 그대로 쓰게 두기 위한 것이다. */
    default Set<String> solvedQuizIdsInCycle(String folderId) {
        return Set.of();
    }
}
