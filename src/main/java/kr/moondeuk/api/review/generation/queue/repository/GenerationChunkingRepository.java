package kr.moondeuk.api.review.generation.queue.repository;

import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.instant;
import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.integer;
import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.intOf;
import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.str;
import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.truncate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking.Status;

// generation_chunking 영속(DEV-694). 청킹 워커는 lock(FOR UPDATE) 으로 파일 행을 잠가 파일당 청킹을 직렬화하고, advance 로
// 커서를 기대한 창에서만 전진시킨다. 청크 종결마다 chunkFinished 로 완료 수를 올리고, markAllChunksDone 이 "청킹 끝(CHUNKED) +
// 완료 수 = 청크 수"를 한 번만 참으로 만든다. 카운터는 반드시 상태 전이와 같은 트랜잭션에서 올린다(호출자 책임).
@Repository
public class GenerationChunkingRepository {

    private static final String COLUMNS = "chunking_id, job_id, file_id, status, windows_total, windows_done, "
            + "windows_failed, next_window, sentences_total, chunks_total, chunks_done, state_json, chunking_attempts, "
            + "failure_code, error_message, finalized_at";

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional
    public void insert(GenerationChunking chunking) {
        Instant now = Instant.now();
        entityManager.createNativeQuery("INSERT INTO generation_chunking (chunking_id, job_id, file_id, status, "
                        + "created_at, updated_at) VALUES (:id, :jobId, :fileId, :status, :now, :now)")
                .setParameter("id", chunking.id())
                .setParameter("jobId", chunking.jobId())
                .setParameter("fileId", chunking.fileId())
                .setParameter("status", chunking.status().name())
                .setParameter("now", now)
                .executeUpdate();
    }

    public Optional<GenerationChunking> find(String jobId, String fileId) {
        return first(entityManager.createNativeQuery("SELECT " + COLUMNS + " FROM generation_chunking "
                        + "WHERE job_id = :jobId AND file_id = :fileId")
                .setParameter("jobId", jobId)
                .setParameter("fileId", fileId)
                .getResultList());
    }

    // 파일 행을 잠가 읽는다 — 같은 파일의 다른 청킹 워커는 이 트랜잭션이 끝날 때까지 기다린다
    @Transactional
    public Optional<GenerationChunking> lock(String jobId, String fileId) {
        return first(entityManager.createNativeQuery("SELECT " + COLUMNS + " FROM generation_chunking "
                        + "WHERE job_id = :jobId AND file_id = :fileId FOR UPDATE")
                .setParameter("jobId", jobId)
                .setParameter("fileId", fileId)
                .getResultList());
    }

    @SuppressWarnings("unchecked")
    public List<GenerationChunking> findAllByJob(String jobId) {
        List<Object[]> rows = entityManager.createNativeQuery("SELECT " + COLUMNS + " FROM generation_chunking "
                        + "WHERE job_id = :jobId ORDER BY created_at, file_id")
                .setParameter("jobId", jobId)
                .getResultList();
        return rows.stream().map(GenerationChunkingRepository::toChunking).toList();
    }

    // PREPARING → next(CHUNKING: md·txt 원문 창 하나) — 창 수 확정. 중복 전달은 0행. PDF 계열은 windowSliced·finishSlicing
    @Transactional
    public boolean startWindows(String id, int windowsTotal, Status next) {
        return update("UPDATE generation_chunking SET status = :next, windows_total = :windowsTotal, updated_at = :now "
                + "WHERE chunking_id = :id AND status = 'PREPARING'", id, query -> query
                .setParameter("next", next.name())
                .setParameter("windowsTotal", windowsTotal));
    }

    // 자르는 중 창 하나를 넣었다(DEV-702) — 정체 감시 기준(updated_at)을 갱신한다. 준비 중이 아니면(파일 실패 등) false: 자르기를 멈춘다
    @Transactional
    public boolean windowSliced(String id) {
        return update("UPDATE generation_chunking SET updated_at = :now "
                + "WHERE chunking_id = :id AND status = 'PREPARING'", id, query -> query);
    }

    // 다 잘랐다(DEV-702) — 창 수 확정, PREPARING → CHUNKING(청킹이 이미 창을 소비했으면) / TRANSCRIBING. 중복·늦은 호출은 0행
    @Transactional
    public boolean finishSlicing(String id, int windowsTotal) {
        return update("UPDATE generation_chunking SET windows_total = :windowsTotal, "
                + "status = CASE WHEN next_window > 0 THEN 'CHUNKING' ELSE 'TRANSCRIBING' END, updated_at = :now "
                + "WHERE chunking_id = :id AND status = 'PREPARING'", id, query -> query
                .setParameter("windowsTotal", windowsTotal));
    }

    @Transactional
    public void windowFinished(String id, boolean failed) {
        String column = failed ? "windows_failed" : "windows_done";
        update("UPDATE generation_chunking SET " + column + " = " + column + " + 1, updated_at = :now "
                + "WHERE chunking_id = :id", id, query -> query);
    }

    // 커서가 expectedNextWindow 일 때만 전진 — 잠금 아래에서도 이중 반영을 막는 마지막 가드.
    // 전진은 성공이라 청킹 연속 실패 수를 0 으로 되돌린다(DEV-705) — 긴 문서에 흩어진 일시 오류가 쌓여 파일을 실패시키지 않게
    @Transactional
    public boolean advance(String id, int expectedNextWindow, int nextWindow, String stateJson, int chunksAdded,
                           int sentencesAdded, Status status) {
        return update("UPDATE generation_chunking SET next_window = :nextWindow, state_json = :stateJson, "
                + "chunks_total = chunks_total + :chunksAdded, sentences_total = sentences_total + :sentencesAdded, "
                + "status = :status, chunking_attempts = 0, updated_at = :now "
                + "WHERE chunking_id = :id AND next_window = :expected", id, query -> query
                .setParameter("nextWindow", nextWindow)
                .setParameter("stateJson", stateJson)
                .setParameter("chunksAdded", chunksAdded)
                .setParameter("sentencesAdded", sentencesAdded)
                .setParameter("status", status.name())
                .setParameter("expected", expectedNextWindow));
    }

    // 파일 청킹 임대(DEV-695) — 비었거나 만료됐을 때만 얻는다. 같은 파일 신호를 여러 워커가 동시에 잡아 같은 창을 임베딩하지 않게.
    // 행 잠금(FOR UPDATE)과 달리 커넥션을 쥐지 않고 임베딩(잠금 밖)까지 덮는다. updated_at 은 건드리지 않는다(정체 감시 기준)
    @Transactional
    public boolean tryLease(String id, Instant now, Instant until) {
        return entityManager.createNativeQuery("UPDATE generation_chunking SET lease_until = :until "
                        + "WHERE chunking_id = :id AND (lease_until IS NULL OR lease_until <= :now)")
                .setParameter("until", until)
                .setParameter("now", now)
                .setParameter("id", id)
                .executeUpdate() == 1;
    }

    @Transactional
    public void releaseLease(String id) {
        entityManager.createNativeQuery("UPDATE generation_chunking SET lease_until = NULL WHERE chunking_id = :id")
                .setParameter("id", id)
                .executeUpdate();
    }

    // 청킹 연속 실패 수를 올리고 새 값을 돌려준다(독 파일 차단) — advance(성공)가 0 으로 되돌린다
    @Transactional
    public int recordChunkingFailure(String id) {
        update("UPDATE generation_chunking SET chunking_attempts = chunking_attempts + 1, updated_at = :now "
                + "WHERE chunking_id = :id", id, query -> query);
        return byId(id).chunkingAttempts();
    }

    // 청크 하나가 종결(COMPLETED·SKIPPED·FAILED)됐다 — 완료 수를 올리고 갱신된 행을 돌려준다
    @Transactional
    public GenerationChunking chunkFinished(String id) {
        update("UPDATE generation_chunking SET chunks_done = chunks_done + 1, updated_at = :now WHERE chunking_id = :id",
                id, query -> query);
        return byId(id);
    }

    // CHUNKED 이고 모든 청크가 끝났으면 한 번만 ALL_CHUNKS_DONE — 이긴 쪽이 파일 마무리를 맡는다
    @Transactional
    public boolean markAllChunksDone(String id) {
        return update("UPDATE generation_chunking SET status = 'ALL_CHUNKS_DONE', updated_at = :now "
                + "WHERE chunking_id = :id AND status = 'CHUNKED' AND chunks_done = chunks_total", id, query -> query);
    }

    @Transactional
    public boolean claimFinalizing(String id) {
        return update("UPDATE generation_chunking SET status = 'FINALIZING', updated_at = :now "
                + "WHERE chunking_id = :id AND status = 'ALL_CHUNKS_DONE'", id, query -> query);
    }

    @Transactional
    public boolean markFinalized(String id) {
        return update("UPDATE generation_chunking SET status = 'FINALIZED', finalized_at = :now, updated_at = :now "
                + "WHERE chunking_id = :id AND status = 'FINALIZING'", id, query -> query);
    }

    // 끝나지 않은 파일만 실패로 — 이미 FINALIZED·FAILED 면 0행
    @Transactional
    public boolean markFailed(String id, String failureCode, String errorMessage) {
        return update("UPDATE generation_chunking SET status = 'FAILED', failure_code = :code, error_message = :message, "
                + "finalized_at = :now, updated_at = :now WHERE chunking_id = :id "
                + "AND status NOT IN ('FINALIZED', 'FAILED')", id, query -> query
                .setParameter("code", failureCode)
                .setParameter("message", truncate(errorMessage)));
    }

    private boolean update(String sql, String id, java.util.function.UnaryOperator<jakarta.persistence.Query> bind) {
        jakarta.persistence.Query query = entityManager.createNativeQuery(sql)
                .setParameter("id", id)
                .setParameter("now", Instant.now());
        return bind.apply(query).executeUpdate() == 1;
    }

    private GenerationChunking byId(String id) {
        return first(entityManager.createNativeQuery("SELECT " + COLUMNS + " FROM generation_chunking "
                        + "WHERE chunking_id = :id")
                .setParameter("id", id)
                .getResultList())
                .orElseThrow(() -> new IllegalStateException("청킹 행이 없음: " + id));
    }

    @SuppressWarnings("unchecked")
    private static Optional<GenerationChunking> first(List<?> rows) {
        return ((List<Object[]>) rows).stream().findFirst().map(GenerationChunkingRepository::toChunking);
    }

    private static GenerationChunking toChunking(Object[] row) {
        return new GenerationChunking(str(row[0]), str(row[1]), str(row[2]), Status.valueOf(str(row[3])),
                integer(row[4]), intOf(row[5]), intOf(row[6]), intOf(row[7]), intOf(row[8]), intOf(row[9]),
                intOf(row[10]), str(row[11]), intOf(row[12]), str(row[13]), str(row[14]), instant(row[15]));
    }
}
