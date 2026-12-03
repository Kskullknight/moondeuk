package kr.moondeuk.api.review.generation.queue.repository;

import java.time.Instant;
import java.util.List;
import java.util.OptionalInt;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

// 정체 감시 조회·선점(DEV-694) — 큐 경로 4개 테이블 공통. 상태가 기준 시각보다 오래 그대로인 단위를 오래된 순으로 찾고,
// 재발행은 updated_at 조건부 선점(republish_count + 1, updated_at = 지금)으로 한다 — ECS 태스크가 여럿이어도 한 번만 이긴다.
@Repository
public class QueueSweepRepository {

    public enum Table {
        WINDOW("generation_window", "window_id"),
        CHUNKING("generation_chunking", "chunking_id"),
        CHUNK("generation_chunk", "chunk_id"),
        BATCH("generation_batch", "batch_id");

        private final String table;
        private final String idColumn;

        Table(String table, String idColumn) {
            this.table = table;
            this.idColumn = idColumn;
        }

        // 번갈아 내보내는 단계의 상태면 큐에 세운 단위만 — 큐 밖에서 차례를 기다리는 단위는 멈춘 게 아니다
        private String heldExcluded(String status) {
            return FairReleaseRepository.Stage.stalledFilter(table, status);
        }
    }

    // 멈춘 단위 — 재발행 메시지를 만들 잡·파일 ID 와 함께
    public record Stalled(String id, String jobId, String fileId) {
    }

    @PersistenceContext
    private EntityManager entityManager;

    @SuppressWarnings("unchecked")
    public List<Stalled> stalled(Table table, String status, Instant before, int limit) {
        List<Object[]> rows = entityManager.createNativeQuery("SELECT " + table.idColumn + ", job_id, file_id FROM "
                        + table.table + " WHERE status = :status AND updated_at < :before" + table.heldExcluded(status)
                        + " ORDER BY updated_at LIMIT :limit")
                .setParameter("status", status)
                .setParameter("before", before)
                .setParameter("limit", limit)
                .getResultList();
        return rows.stream().map(row -> new Stalled(row[0].toString(), row[1].toString(), row[2].toString())).toList();
    }

    // 이번 호출이 선점했으면 새 재발행 횟수, 아니면 비어 있음
    @Transactional
    public OptionalInt claim(Table table, String id, String status, Instant before) {
        int updated = entityManager.createNativeQuery("UPDATE " + table.table + " SET republish_count = republish_count + 1, "
                        + "updated_at = :now WHERE " + table.idColumn + " = :id AND status = :status AND updated_at < :before"
                        + table.heldExcluded(status))
                .setParameter("now", Instant.now())
                .setParameter("id", id)
                .setParameter("status", status)
                .setParameter("before", before)
                .executeUpdate();
        if (updated != 1) {
            return OptionalInt.empty();
        }
        Number count = (Number) entityManager.createNativeQuery("SELECT republish_count FROM " + table.table + " WHERE "
                        + table.idColumn + " = :id")
                .setParameter("id", id)
                .getSingleResult();
        return OptionalInt.of(count.intValue());
    }

    // 마무리 선점 뒤 죽은 파일 — ALL_CHUNKS_DONE 으로 되돌려 다시 마무리하게 한다
    @Transactional
    public boolean revertFinalizing(String chunkingId, Instant before) {
        return entityManager.createNativeQuery("UPDATE generation_chunking SET status = 'ALL_CHUNKS_DONE', updated_at = :now "
                        + "WHERE chunking_id = :id AND status = 'FINALIZING' AND updated_at < :before")
                .setParameter("now", Instant.now())
                .setParameter("id", chunkingId)
                .setParameter("before", before)
                .executeUpdate() == 1;
    }

    // 모든 파일이 끝났는데 RUNNING 으로 오래 남은 큐 잡 — 잡 마무리 호출이 유실됐다
    @SuppressWarnings("unchecked")
    public List<String> settledRunningJobs(Instant before, int limit) {
        List<Object> rows = entityManager.createNativeQuery("SELECT j.job_id FROM quiz_generation_job j "
                        + "WHERE j.pipeline = 'QUEUE' AND j.status = 'RUNNING' AND j.updated_at < :before "
                        + "AND NOT EXISTS (SELECT 1 FROM quiz_generation_job_file f WHERE f.job_id = j.job_id "
                        + "AND f.status = 'PENDING') ORDER BY j.updated_at LIMIT :limit")
                .setParameter("before", before)
                .setParameter("limit", limit)
                .getResultList();
        return rows.stream().map(Object::toString).toList();
    }

    // RUNNING 큐 잡 수(DEV-695) — 활성 잡 게이지. 정체 감시가 1분마다 센다
    public int countRunningJobs() {
        return ((Number) entityManager.createNativeQuery("SELECT COUNT(*) FROM quiz_generation_job "
                        + "WHERE pipeline = 'QUEUE' AND status = 'RUNNING'")
                .getSingleResult()).intValue();
    }
}
