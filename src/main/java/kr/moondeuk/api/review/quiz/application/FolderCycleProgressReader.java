package kr.moondeuk.api.review.quiz.application;

import kr.moondeuk.api.review.quiz.application.dto.FolderCycleProgress;

import java.util.Collection;
import java.util.Map;

// 폴더별 회독 진척 읽기 포트(DEV-682) — 회독 규칙을 가진 리포트 모듈이 구현한다(quiz → report 의존을 만들지 않는다).
public interface FolderCycleProgressReader {

    /** 요청한 모든 폴더의 진척 — 한 번에 읽어 목록 조회의 N+1 을 피한다. */
    Map<String, FolderCycleProgress> progressOf(Collection<String> folderIds);
}
