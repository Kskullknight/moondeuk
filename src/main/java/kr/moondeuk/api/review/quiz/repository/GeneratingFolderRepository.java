package kr.moondeuk.api.review.quiz.repository;

import java.util.List;

import kr.moondeuk.api.review.quiz.domain.Quiz;

// 생성 중 폴더 쓰기(DEV-694) — 큐 워커 전용. 폴더 애그리거트 save 는 메모리에 없는 문항을 soft delete 하므로 생성 중 폴더에는
// 쓰지 않고, 문항 행 추가·이름·소스·생성 중 표식을 네이티브 INSERT/UPDATE 로만 바꾼다. 같은 트랜잭션에 이미 올라온 폴더 엔티티에는
// 반영되지 않는다 — 워커는 폴더를 읽지 않고 쓰기만 한다. 구현은 QuizFolderRepositoryImpl.
public interface GeneratingFolderRepository {

    /** 문항 행만 추가한다(보기 순서·정답 번호·리포트 메타·출처 그대로). 폴더 행은 건드리지 않는다. */
    void appendQuizzes(String folderId, List<Quiz> quizzes);

    /** 생성 중 표식을 푼다 — 그 잡이 걸어 둔 표식일 때만. 이번 호출이 풀었으면 true. */
    boolean releaseGenerating(String folderId, String jobId);

    /** 이름만 바꾼다(생성 완료 시 AI 제목). */
    void rename(String folderId, String name);

    /** 소스에서 뺀다(생성에 실패한 파일). */
    void removeSources(String folderId, List<String> fileIds);
}
