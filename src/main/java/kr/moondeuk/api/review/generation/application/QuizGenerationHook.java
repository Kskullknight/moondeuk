package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.quiz.domain.QuizFolderPurpose;

/**
 * 생성 잡을 다른 도메인이 지켜보는 확장점(리그 v3 — 사용자 리그의 리그 문제집). 잡 ID 로 자기 잡인지 판단한다.
 * 관심 없는 잡이면 NORMAL·무시. 생성 파이프라인은 결과 통지 실패로 잡 결과를 바꾸지 않는다(로그만).
 */
public interface QuizGenerationHook {

    // 폴더를 만들기 직전에 묻는다. LEAGUE 면 폴더를 리그 문제집으로 만들고 복습 카드·즉시 푸시를 건너뛴다.
    QuizFolderPurpose folderPurpose(String jobId);

    // 잡 SUCCEEDED 저장·정산 뒤
    void onSucceeded(String jobId, String folderId);

    // 잡 FAILED 저장·정산 뒤
    void onFailed(String jobId);
}
