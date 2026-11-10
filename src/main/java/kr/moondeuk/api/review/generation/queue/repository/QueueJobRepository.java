package kr.moondeuk.api.review.generation.queue.repository;

import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.truncate;

import java.time.Instant;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;

// 큐 경로의 잡 상태 쓰기(DEV-694). 파일이 여러 워커에서 동시에 끝나므로 잡 애그리거트 저장(파일 행을 전부 지우고 다시 넣는다)을
// 쓰지 않고 파일 행 하나·잡 행 하나를 조건부 UPDATE 로 바꾼다. 같은 트랜잭션에 이미 올라온 잡 엔티티에는 반영되지 않는다.
@Repository
public class QueueJobRepository {

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional
    public boolean markFileSucceeded(String jobId, String fileId) {
        return entityManager.createNativeQuery("UPDATE quiz_generation_job_file SET status = 'SUCCEEDED' "
                        + "WHERE job_id = :jobId AND file_id = :fileId AND status = 'PENDING'")
                .setParameter("jobId", jobId)
                .setParameter("fileId", fileId)
                .executeUpdate() > 0;
    }

    @Transactional
    public boolean markFileFailed(String jobId, String fileId, QuizGenerationFailureCode code, String message) {
        return entityManager.createNativeQuery("UPDATE quiz_generation_job_file SET status = 'FAILED', "
                        + "failure_code = :code, error_message = :message "
                        + "WHERE job_id = :jobId AND file_id = :fileId AND status = 'PENDING'")
                .setParameter("code", code.name())
                .setParameter("message", truncate(message))
                .setParameter("jobId", jobId)
                .setParameter("fileId", fileId)
                .executeUpdate() > 0;
    }

    public int countPendingFiles(String jobId) {
        return ((Number) entityManager.createNativeQuery("SELECT COUNT(*) FROM quiz_generation_job_file "
                        + "WHERE job_id = :jobId AND status = 'PENDING'")
                .setParameter("jobId", jobId)
                .getSingleResult()).intValue();
    }

    // 첫 문항 공개 시각(DEV-695) — 잡마다 한 번만. 이긴 쪽이 첫 문항 시간을 잰다. 문항 추가와 같은 트랜잭션에서 부른다
    @Transactional
    public boolean markFirstQuiz(String jobId, Instant at) {
        return entityManager.createNativeQuery("UPDATE quiz_generation_job SET first_quiz_at = :at "
                        + "WHERE job_id = :jobId AND first_quiz_at IS NULL")
                .setParameter("at", at)
                .setParameter("jobId", jobId)
                .executeUpdate() == 1;
    }

    // RUNNING → SUCCEEDED 한 번만 — 이긴 쪽이 정산·푸시한다. 폴더명은 AI 제목이 적용된 최종 이름
    @Transactional
    public boolean succeed(String jobId, String folderName) {
        return entityManager.createNativeQuery("UPDATE quiz_generation_job SET status = 'SUCCEEDED', progress = 100, "
                        + "folder_name = :folderName, updated_at = :now WHERE job_id = :jobId AND status = 'RUNNING'")
                .setParameter("folderName", folderName)
                .setParameter("now", Instant.now())
                .setParameter("jobId", jobId)
                .executeUpdate() == 1;
    }

    // RUNNING → FAILED 한 번만 — 폴더 ID 는 지운다(폴더 ID 는 성공·진행 중에만이라는 응답 계약)
    @Transactional
    public boolean fail(String jobId, QuizGenerationFailureCode code, String message) {
        return entityManager.createNativeQuery("UPDATE quiz_generation_job SET status = 'FAILED', failure_code = :code, "
                        + "error_message = :message, folder_id = NULL, updated_at = :now "
                        + "WHERE job_id = :jobId AND status = 'RUNNING'")
                .setParameter("code", code.name())
                .setParameter("message", truncate(message))
                .setParameter("now", Instant.now())
                .setParameter("jobId", jobId)
                .executeUpdate() == 1;
    }

    // 잡 안에서 실패로 흘린 단위 수(DEV-705) — 창(빈 창)·청크·묶음의 FAILED 행. "성공했지만 문항이 빠진" 잡을 완료 로그 한 줄로 식별한다.
    // 세 테이블 모두 (job_id, …) 인덱스가 있어 COUNT 만 한다(본문 컬럼 없음)
    public record FailedUnits(int windows, int chunks, int batches) {

        public int total() {
            return windows + chunks + batches;
        }
    }

    public FailedUnits countFailedUnits(String jobId) {
        Object[] row = (Object[]) entityManager.createNativeQuery("SELECT "
                        + "(SELECT COUNT(*) FROM generation_window WHERE job_id = :jobId AND status = 'FAILED'), "
                        + "(SELECT COUNT(*) FROM generation_chunk WHERE job_id = :jobId AND status = 'FAILED'), "
                        + "(SELECT COUNT(*) FROM generation_batch WHERE job_id = :jobId AND status = 'FAILED')")
                .setParameter("jobId", jobId)
                .getSingleResult();
        return new FailedUnits(((Number) row[0]).intValue(), ((Number) row[1]).intValue(), ((Number) row[2]).intValue());
    }

    // 파일 하나가 폴더에 공개한 문항 수(삭제 제외) — 파일 마무리의 성공·실패 판정. 같은 트랜잭션의 INSERT 도 센다
    public int countQuizzes(String folderId, String fileId) {
        return ((Number) entityManager.createNativeQuery("SELECT COUNT(*) FROM quiz WHERE folder_id = :folderId "
                        + "AND source_file_id = :fileId AND is_deleted = 0")
                .setParameter("folderId", folderId)
                .setParameter("fileId", fileId)
                .getSingleResult()).intValue();
    }
}
