package kr.moondeuk.api.review.generation.queue.repository;

import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.intOf;
import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.str;
import static kr.moondeuk.api.review.generation.queue.repository.NativeRows.truncate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch.Status;

// generation_batch 영속(DEV-694). 생성(PENDING→GENERATED)·필터(GENERATED→DONE)·실패(끝나지 않은 묶음→FAILED) 전이를
// 조건부 UPDATE 로 — 재전달된 메시지는 0행을 보고 결과를 버린다.
@Repository
public class GenerationBatchRepository {

    private static final String COLUMNS = "batch_id, chunk_id, job_id, file_id, batch_index, status, concepts_json, "
            + "generated_json, dropped, verdicts_json, kept, error_message";

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional
    public void insertAll(List<GenerationBatch> batches) {
        Instant now = Instant.now();
        for (GenerationBatch batch : batches) {
            entityManager.createNativeQuery("INSERT INTO generation_batch (batch_id, chunk_id, job_id, file_id, "
                            + "batch_index, status, concepts_json, created_at, updated_at) VALUES (:id, :chunkId, :jobId, "
                            + ":fileId, :batchIndex, :status, :conceptsJson, :now, :now)")
                    .setParameter("id", batch.id())
                    .setParameter("chunkId", batch.chunkId())
                    .setParameter("jobId", batch.jobId())
                    .setParameter("fileId", batch.fileId())
                    .setParameter("batchIndex", batch.batchIndex())
                    .setParameter("status", batch.status().name())
                    .setParameter("conceptsJson", batch.conceptsJson())
                    .setParameter("now", now)
                    .executeUpdate();
        }
    }

    public Optional<GenerationBatch> findById(String id) {
        return first(entityManager.createNativeQuery("SELECT " + COLUMNS + " FROM generation_batch WHERE batch_id = :id")
                .setParameter("id", id).getResultList());
    }

    @SuppressWarnings("unchecked")
    public List<GenerationBatch> findAllByChunk(String chunkId) {
        List<Object[]> rows = entityManager.createNativeQuery("SELECT " + COLUMNS + " FROM generation_batch "
                        + "WHERE chunk_id = :chunkId ORDER BY batch_index")
                .setParameter("chunkId", chunkId)
                .getResultList();
        return rows.stream().map(GenerationBatchRepository::toBatch).toList();
    }

    @Transactional
    public boolean markGenerated(String id, String generatedJson, int dropped) {
        return update("UPDATE generation_batch SET status = 'GENERATED', generated_json = :generated, dropped = :dropped, "
                + "updated_at = :now WHERE batch_id = :id AND status = 'PENDING'", id, query -> query
                .setParameter("generated", generatedJson)
                .setParameter("dropped", dropped));
    }

    @Transactional
    public boolean markDone(String id, String verdictsJson, int kept) {
        return update("UPDATE generation_batch SET status = 'DONE', verdicts_json = :verdicts, kept = :kept, "
                + "updated_at = :now WHERE batch_id = :id AND status = 'GENERATED'", id, query -> query
                .setParameter("verdicts", verdictsJson)
                .setParameter("kept", kept));
    }

    @Transactional
    public boolean markFailed(String id, String errorMessage) {
        return update("UPDATE generation_batch SET status = 'FAILED', error_message = :message, updated_at = :now "
                + "WHERE batch_id = :id AND status IN ('PENDING', 'GENERATED')", id, query -> query
                .setParameter("message", truncate(errorMessage)));
    }

    private boolean update(String sql, String id, UnaryOperator<Query> bind) {
        Query query = entityManager.createNativeQuery(sql)
                .setParameter("id", id)
                .setParameter("now", Instant.now());
        return bind.apply(query).executeUpdate() == 1;
    }

    @SuppressWarnings("unchecked")
    private static Optional<GenerationBatch> first(List<?> rows) {
        return ((List<Object[]>) rows).stream().findFirst().map(GenerationBatchRepository::toBatch);
    }

    private static GenerationBatch toBatch(Object[] row) {
        return new GenerationBatch(str(row[0]), str(row[1]), str(row[2]), str(row[3]), intOf(row[4]),
                Status.valueOf(str(row[5])), str(row[6]), str(row[7]), intOf(row[8]), str(row[9]), intOf(row[10]),
                str(row[11]));
    }
}
