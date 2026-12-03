package kr.moondeuk.api.review.generation.queue.repository;

import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.instant;
import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.integer;
import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.intOf;
import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.longOf;
import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.str;
import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.truncate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow.Status;

// generation_window 영속(DEV-694). EntityManager 네이티브 쿼리 — 워커 트랜잭션의 커넥션을 그대로 쓴다(DEV-609 풀 교착 교훈).
// 상태 전이는 PENDING 에서만 — 재전달·DLQ 리스너가 겹쳐도 영향 행 1 인 쪽만 이긴다.
@Repository
public class GenerationWindowRepository {

    private static final String COLUMNS = "window_id, job_id, file_id, window_index, page_start, page_end, s3_key, "
            + "status, text, chars, duration_ms, error_message";
    // 조회 전용 — INSERT 는 두 시각을 비워 둔다(큐 밖에서 기다리는 창). 두 시각은 FairReleaseRepository 가 채운다
    private static final String SELECT_COLUMNS = COLUMNS + ", published_at, started_at";

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional
    public void insertAll(List<GenerationWindow> windows) {
        Instant now = Instant.now();
        for (GenerationWindow window : windows) {
            entityManager.createNativeQuery("INSERT INTO generation_window (" + COLUMNS
                            + ", republish_count, created_at, updated_at) VALUES (:id, :jobId, :fileId, :windowIndex, "
                            + ":pageStart, :pageEnd, :s3Key, :status, :text, :chars, :durationMs, :errorMessage, 0, "
                            + ":now, :now)")
                    .setParameter("id", window.id())
                    .setParameter("jobId", window.jobId())
                    .setParameter("fileId", window.fileId())
                    .setParameter("windowIndex", window.windowIndex())
                    .setParameter("pageStart", window.pageStart())
                    .setParameter("pageEnd", window.pageEnd())
                    .setParameter("s3Key", window.s3Key())
                    .setParameter("status", window.status().name())
                    .setParameter("text", window.text())
                    .setParameter("chars", window.chars())
                    .setParameter("durationMs", window.durationMs())
                    .setParameter("errorMessage", window.errorMessage())
                    .setParameter("now", now)
                    .executeUpdate();
        }
    }

    // 같은 (잡, 파일, 창 번호)가 없을 때만 넣는다(DEV-702) — 다시 자르기·중복 전달이 이미 넣은 창을 건너뛴다. 넣었으면 true
    @Transactional
    public boolean insertIfAbsent(GenerationWindow window) {
        return entityManager.createNativeQuery("INSERT IGNORE INTO generation_window (" + COLUMNS
                        + ", republish_count, created_at, updated_at) VALUES (:id, :jobId, :fileId, :windowIndex, "
                        + ":pageStart, :pageEnd, :s3Key, :status, :text, :chars, :durationMs, :errorMessage, 0, "
                        + ":now, :now)")
                .setParameter("id", window.id())
                .setParameter("jobId", window.jobId())
                .setParameter("fileId", window.fileId())
                .setParameter("windowIndex", window.windowIndex())
                .setParameter("pageStart", window.pageStart())
                .setParameter("pageEnd", window.pageEnd())
                .setParameter("s3Key", window.s3Key())
                .setParameter("status", window.status().name())
                .setParameter("text", window.text())
                .setParameter("chars", window.chars())
                .setParameter("durationMs", window.durationMs())
                .setParameter("errorMessage", window.errorMessage())
                .setParameter("now", Instant.now())
                .executeUpdate() == 1;
    }

    public Optional<GenerationWindow> findById(String id) {
        return first(entityManager.createNativeQuery("SELECT " + SELECT_COLUMNS + " FROM generation_window WHERE window_id = :id")
                .setParameter("id", id).getResultList());
    }

    public Optional<GenerationWindow> findByIndex(String jobId, String fileId, int windowIndex) {
        return first(entityManager.createNativeQuery("SELECT " + SELECT_COLUMNS + " FROM generation_window "
                        + "WHERE job_id = :jobId AND file_id = :fileId AND window_index = :windowIndex")
                .setParameter("jobId", jobId)
                .setParameter("fileId", fileId)
                .setParameter("windowIndex", windowIndex)
                .getResultList());
    }

    @SuppressWarnings("unchecked")
    public List<GenerationWindow> findAllByFile(String jobId, String fileId) {
        List<Object[]> rows = entityManager.createNativeQuery("SELECT " + SELECT_COLUMNS + " FROM generation_window "
                        + "WHERE job_id = :jobId AND file_id = :fileId ORDER BY window_index")
                .setParameter("jobId", jobId)
                .setParameter("fileId", fileId)
                .getResultList();
        return rows.stream().map(GenerationWindowRepository::toWindow).toList();
    }

    @Transactional
    public boolean markDone(String id, String text, long durationMs) {
        return entityManager.createNativeQuery("UPDATE generation_window SET status = 'DONE', text = :text, "
                        + "chars = :chars, duration_ms = :durationMs, updated_at = :now "
                        + "WHERE window_id = :id AND status = 'PENDING'")
                .setParameter("text", text)
                .setParameter("chars", text.length())
                .setParameter("durationMs", durationMs)
                .setParameter("now", Instant.now())
                .setParameter("id", id)
                .executeUpdate() == 1;
    }

    @Transactional
    public boolean markFailed(String id, String errorMessage) {
        return entityManager.createNativeQuery("UPDATE generation_window SET status = 'FAILED', "
                        + "error_message = :errorMessage, updated_at = :now WHERE window_id = :id AND status = 'PENDING'")
                .setParameter("errorMessage", truncate(errorMessage))
                .setParameter("now", Instant.now())
                .setParameter("id", id)
                .executeUpdate() == 1;
    }

    @SuppressWarnings("unchecked")
    private static Optional<GenerationWindow> first(List<?> rows) {
        return ((List<Object[]>) rows).stream().findFirst().map(GenerationWindowRepository::toWindow);
    }

    private static GenerationWindow toWindow(Object[] row) {
        return new GenerationWindow(str(row[0]), str(row[1]), str(row[2]), intOf(row[3]), integer(row[4]),
                integer(row[5]), str(row[6]), Status.valueOf(str(row[7])), str(row[8]), integer(row[9]),
                longOf(row[10]), str(row[11]), instant(row[12]), instant(row[13]));
    }
}
