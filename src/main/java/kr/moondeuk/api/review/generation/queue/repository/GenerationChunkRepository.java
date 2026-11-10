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
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk.Status;

// generation_chunk 영속(DEV-694). 개념 워커의 전이(PENDING → CONCEPTED·SKIPPED·COMPLETED(단어장)·FAILED)와 필터 워커의
// 묶음 카운터(batchFinished → completeIfAllBatches)를 조건부 UPDATE 로 한다. 카운터는 묶음 종결과 같은 트랜잭션에서 올린다(호출자 책임).
@Repository
public class GenerationChunkRepository {

    private static final String COLUMNS = "chunk_id, job_id, file_id, seq, status, text, sentences_json, knowledge_type, "
            + "route_reason, title, learning_goal, vocab_json, batches_total, batches_done, batches_failed, stage, "
            + "error_message";

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional
    public void insertAll(List<GenerationChunk> chunks) {
        Instant now = Instant.now();
        for (GenerationChunk chunk : chunks) {
            entityManager.createNativeQuery("INSERT INTO generation_chunk (chunk_id, job_id, file_id, seq, status, text, "
                            + "sentences_json, created_at, updated_at) VALUES (:id, :jobId, :fileId, :seq, :status, :text, "
                            + ":sentencesJson, :now, :now)")
                    .setParameter("id", chunk.id())
                    .setParameter("jobId", chunk.jobId())
                    .setParameter("fileId", chunk.fileId())
                    .setParameter("seq", chunk.seq())
                    .setParameter("status", chunk.status().name())
                    .setParameter("text", chunk.text())
                    .setParameter("sentencesJson", chunk.sentencesJson())
                    .setParameter("now", now)
                    .executeUpdate();
        }
    }

    public Optional<GenerationChunk> findById(String id) {
        return first(entityManager.createNativeQuery("SELECT " + COLUMNS + " FROM generation_chunk WHERE chunk_id = :id")
                .setParameter("id", id).getResultList());
    }

    @SuppressWarnings("unchecked")
    public List<GenerationChunk> findAllByFile(String jobId, String fileId) {
        List<Object[]> rows = entityManager.createNativeQuery("SELECT " + COLUMNS + " FROM generation_chunk "
                        + "WHERE job_id = :jobId AND file_id = :fileId ORDER BY seq")
                .setParameter("jobId", jobId)
                .setParameter("fileId", fileId)
                .getResultList();
        return rows.stream().map(GenerationChunkRepository::toChunk).toList();
    }

    // 진행률 집계(DEV-705) — 잡의 청크를 (파일, 상태, 묶음 수, 끝난 묶음 수) 로 묶어 개수만 읽는다. 진행률(QueueProgress)은 메시지마다
    // 불리는데 이 넷만 쓰므로 본문(text·sentences_json·vocab_json, mediumtext)을 파일 전 청크만큼 읽지 않는다. uk(job_id, file_id, seq) 로 잡 범위만 훑는다
    public record ProgressGroup(String fileId, Status status, int batchesTotal, int batchesDone, int count) {
    }

    @SuppressWarnings("unchecked")
    public List<ProgressGroup> progressGroupsByJob(String jobId) {
        List<Object[]> rows = entityManager.createNativeQuery("SELECT file_id, status, batches_total, batches_done, COUNT(*) "
                        + "FROM generation_chunk WHERE job_id = :jobId GROUP BY file_id, status, batches_total, batches_done")
                .setParameter("jobId", jobId)
                .getResultList();
        return rows.stream().map(row -> new ProgressGroup(str(row[0]), Status.valueOf(str(row[1])), intOf(row[2]),
                intOf(row[3]), intOf(row[4]))).toList();
    }

    // 개념 추출 완료 — 묶음 수를 확정한다. title 은 varchar(100)(주제 제목과 같은 상한)
    @Transactional
    public boolean markConcepted(String id, String title, String learningGoal, String knowledgeType, String routeReason,
                                 int batchesTotal) {
        return update("UPDATE generation_chunk SET status = 'CONCEPTED', title = :title, learning_goal = :goal, "
                + "knowledge_type = :kt, route_reason = :reason, batches_total = :batches, updated_at = :now "
                + "WHERE chunk_id = :id AND status = 'PENDING'", id, query -> describe(query, title, learningGoal,
                knowledgeType, routeReason).setParameter("batches", batchesTotal));
    }

    // 개념이 없는 청크(목차·표지 등) — 문항 없이 끝
    @Transactional
    public boolean markSkipped(String id, String title, String learningGoal, String knowledgeType, String routeReason) {
        return update("UPDATE generation_chunk SET status = 'SKIPPED', title = :title, learning_goal = :goal, "
                + "knowledge_type = :kt, route_reason = :reason, updated_at = :now "
                + "WHERE chunk_id = :id AND status = 'PENDING'", id, query -> describe(query, title, learningGoal,
                knowledgeType, routeReason));
    }

    // 단어장 청크 — 묶음 없이 단어 항목만 남기고 끝(문항은 파일 마무리에서 파일 전체 100개 선별)
    @Transactional
    public boolean markVocab(String id, String title, String learningGoal, String vocabJson, String routeReason) {
        return update("UPDATE generation_chunk SET status = 'COMPLETED', title = :title, learning_goal = :goal, "
                + "knowledge_type = :kt, route_reason = :reason, vocab_json = :vocab, updated_at = :now "
                + "WHERE chunk_id = :id AND status = 'PENDING'", id, query -> describe(query, title, learningGoal,
                GenerationChunk.VOCAB, routeReason).setParameter("vocab", vocabJson));
    }

    @Transactional
    public boolean markFailed(String id, String stage, String errorMessage) {
        return update("UPDATE generation_chunk SET status = 'FAILED', stage = :stage, error_message = :message, "
                + "updated_at = :now WHERE chunk_id = :id AND status IN ('PENDING', 'CONCEPTED')", id, query -> query
                .setParameter("stage", stage)
                .setParameter("message", truncate(errorMessage)));
    }

    // 묶음 하나가 종결(DONE·FAILED)됐다 — 완료(실패면 실패도) 수를 올리고 갱신된 행을 돌려준다
    @Transactional
    public GenerationChunk batchFinished(String id, boolean failed) {
        String failedIncrement = failed ? ", batches_failed = batches_failed + 1" : "";
        update("UPDATE generation_chunk SET batches_done = batches_done + 1" + failedIncrement + ", updated_at = :now "
                + "WHERE chunk_id = :id", id, query -> query);
        return findById(id).orElseThrow(() -> new IllegalStateException("청크 행이 없음: " + id));
    }

    // 모든 묶음이 끝났으면 한 번만 종결 — 전부 실패면 FAILED(generate 단계), 아니면 COMPLETED. 이긴 쪽이 파일 카운터를 올린다
    @Transactional
    public boolean completeIfAllBatches(String id) {
        return update("UPDATE generation_chunk SET "
                + "status = CASE WHEN batches_failed = batches_total THEN 'FAILED' ELSE 'COMPLETED' END, "
                + "stage = CASE WHEN batches_failed = batches_total THEN 'generate' ELSE stage END, updated_at = :now "
                + "WHERE chunk_id = :id AND status = 'CONCEPTED' AND batches_done = batches_total", id, query -> query);
    }

    private static Query describe(Query query, String title, String learningGoal, String knowledgeType,
                                  String routeReason) {
        return query.setParameter("title", title)
                .setParameter("goal", truncate(learningGoal))
                .setParameter("kt", knowledgeType)
                .setParameter("reason", truncate(routeReason));
    }

    private boolean update(String sql, String id, UnaryOperator<Query> bind) {
        Query query = entityManager.createNativeQuery(sql)
                .setParameter("id", id)
                .setParameter("now", Instant.now());
        return bind.apply(query).executeUpdate() == 1;
    }

    @SuppressWarnings("unchecked")
    private static Optional<GenerationChunk> first(List<?> rows) {
        return ((List<Object[]>) rows).stream().findFirst().map(GenerationChunkRepository::toChunk);
    }

    private static GenerationChunk toChunk(Object[] row) {
        return new GenerationChunk(str(row[0]), str(row[1]), str(row[2]), intOf(row[3]), Status.valueOf(str(row[4])),
                str(row[5]), str(row[6]), str(row[7]), str(row[8]), str(row[9]), str(row[10]), str(row[11]),
                intOf(row[12]), intOf(row[13]), intOf(row[14]), str(row[15]), str(row[16]));
    }
}
