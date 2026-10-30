package kr.moondeuk.api.review.generation.repository;

import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface QuizGenerationJobRepository {

    QuizGenerationJob save(QuizGenerationJob job);

    // 일일 공정사용 가드(2026-10 개편) — 기준 시각 이후 생성 시작한 파일 수
    int countFilesStartedSince(String memberId, Instant since);

    // 재생성 폴더 선점에 진 잡 행 정리용(DEV-634)
    void deleteById(String jobId);

    Optional<QuizGenerationJob> findById(String jobId);

    // 서버 재기동 시 PENDING/RUNNING 잔류분 조회 — 크레딧 정산 후 bulk-fail 전 사용
    List<QuizGenerationJob> findAllUnfinished();

    // 진행 중 동일 생성 요청 중복 방지(2.0 호환) — 그 회원의 PENDING/RUNNING 잡
    List<QuizGenerationJob> findAllUnfinishedByMemberId(String memberId);

    // 서버 재기동 시 PENDING/RUNNING 잔류분 정리
    int markAllUnfinishedAsFailed();
}
