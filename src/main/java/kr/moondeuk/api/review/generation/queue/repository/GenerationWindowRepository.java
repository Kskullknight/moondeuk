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
    // 조회 전용 — INSERT 는 두 시각을 비워 둔다(큐 밖에서 기다리는 창)
    private static final String SELECT_COLUMNS = COLUMNS + ", published_at, started_at";
    // 큐 밖에서 기다리는 창 — 세운 적도 꺼낸 적도 없다(구버전이 넣은 창은 꺼낼 때 두 시각을 함께 채운다)
    private static final String HELD = "status = 'PENDING' AND published_at IS NULL AND started_at IS NULL";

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

    // 워커가 창을 처음 꺼냈다 — 이 호출이 처음이면 true. 구버전이 세운 창(published_at NULL)은 여기서 함께 채운다.
    // updated_at 도 올려 정체 감시 시계를 꺼낸 때부터 다시 돌린다
    @Transactional
    public boolean markStarted(String id) {
        return entityManager.createNativeQuery("UPDATE generation_window SET started_at = :now, "
                        + "published_at = COALESCE(published_at, :now), updated_at = :now "
                        + "WHERE window_id = :id AND status = 'PENDING' AND started_at IS NULL")
                .setParameter("now", Instant.now())
                .setParameter("id", id)
                .executeUpdate() == 1;
    }

    // 이 퀴즈 생성 작업에서 큐에 서 있는 창(세웠고 아직 아무도 안 꺼낸 창)이 inLine 개보다 적으면, 큐 밖 창을 먼저 잘린 순서로
    // 모자란 만큼 세운 것으로 표시하고 돌려준다 — 호출자가 커밋 뒤 메시지를 낸다. inLine 이 0 이하면 큐 밖 창을 전부 세운다.
    // 동시에 불리면 SKIP LOCKED 로 서로 다른 창을 집어 잠깐 inLine 을 넘을 수 있다 — 다음 호출이 세우지 않아 다시 줄어든다
    @Transactional
    @SuppressWarnings("unchecked")
    public List<GenerationWindow> release(String jobId, int inLine) {
        int room = Integer.MAX_VALUE;
        if (inLine > 0) {
            Number waiting = (Number) entityManager.createNativeQuery("SELECT COUNT(*) FROM generation_window "
                            + "WHERE job_id = :jobId AND status = 'PENDING' AND published_at IS NOT NULL "
                            + "AND started_at IS NULL")
                    .setParameter("jobId", jobId)
                    .getSingleResult();
            room = inLine - waiting.intValue();
            if (room <= 0) {
                return List.of();
            }
        }
        List<Object[]> rows = entityManager.createNativeQuery("SELECT " + SELECT_COLUMNS + " FROM generation_window "
                        + "WHERE job_id = :jobId AND " + HELD + " ORDER BY created_at, file_id, window_index LIMIT :room "
                        + "FOR UPDATE SKIP LOCKED")
                .setParameter("jobId", jobId)
                .setParameter("room", room)
                .getResultList();
        Instant now = Instant.now();
        return rows.stream().map(GenerationWindowRepository::toWindow)
                .filter(window -> entityManager.createNativeQuery("UPDATE generation_window SET published_at = :now, "
                                + "updated_at = :now WHERE window_id = :id AND " + HELD)
                        .setParameter("now", now)
                        .setParameter("id", window.id())
                        .executeUpdate() == 1)
                .toList();
    }

    // 큐 밖에서 기다리는 창이 남은 퀴즈 생성 작업 — 정체 감시가 끊긴 내보내기를 잇는 데 쓴다
    @SuppressWarnings("unchecked")
    public List<String> jobsWithHeld(int limit) {
        List<Object> rows = entityManager.createNativeQuery("SELECT DISTINCT job_id FROM generation_window WHERE " + HELD
                        + " LIMIT :limit")
                .setParameter("limit", limit)
                .getResultList();
        return rows.stream().map(Object::toString).toList();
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
