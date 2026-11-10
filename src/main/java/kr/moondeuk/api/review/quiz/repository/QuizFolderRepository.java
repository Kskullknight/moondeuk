package kr.moondeuk.api.review.quiz.repository;

import kr.moondeuk.api.review.quiz.domain.QuizFolder;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface QuizFolderRepository {

    QuizFolder save(QuizFolder folder);

    // 소유자 경로용 — 삭제된 폴더와 리그 문제집(LEAGUE)은 empty(리그 v3)
    Optional<QuizFolder> findById(String folderId);

    // 리그 경로용 — 리그 문제집까지 읽는다(삭제된 폴더·null id 는 empty). 리그 패키지 밖에서 쓰지 않는다.
    // 기본 구현은 용도를 구분하지 않는 테스트 대역용이다 — 운영 구현이 재정의한다.
    default Optional<QuizFolder> findIncludingLeagueById(String folderId) {
        return folderId == null ? Optional.empty() : findById(folderId);
    }

    // 회원의 폴더 목록 — 삭제된 폴더·리그 문제집 제외, 최근 수정순
    List<QuizFolder> findAllByMemberId(String memberId);

    // 폴더와 포함된 퀴즈 전체를 soft-delete 한다 (FR-QUIZ-13, NFR-08)
    void delete(QuizFolder folder);

    // 재생성 상태(DEV-634) — 도메인 QuizFolder 에 싣지 않는 읽기 모델.
    // activeJobId 는 regeneration_job_id 가 가리키는 잡이 PENDING/RUNNING 일 때만, 아니면 null.
    record RegenerationState(Instant regeneratedAt, String activeJobId) {}

    RegenerationState regenerationState(String folderId);

    /**
     * 폴더 단위 재생성 선점. 락이 비었거나 잠근 잡이 끝났거나(없는 잡 포함) 하면 덮어쓴다.
     * 폴더가 이미 그 리포트 완료 뒤에 재생성됐으면(regenerated_at ≥ reportCompletedAt) 선점하지 않는다 —
     * 검증과 선점 사이에 앞선 재생성이 끝나도 같은 리포트로 두 번 재생성되지 않게 한다.
     * @return 이번 호출이 선점했으면 true — 동시 요청 중 하나만 true
     */
    boolean claimRegeneration(String folderId, String jobId, Instant reportCompletedAt);

    /** 선점한 잡 본인일 때만 푼다. */
    void releaseRegeneration(String folderId, String jobId);

    /** 재생성 성공 시각 기록. */
    void markRegenerated(String folderId, Instant now);
}
