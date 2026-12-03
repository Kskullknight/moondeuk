package kr.moondeuk.api.review.generation.queue.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

// 번갈아 내보내기의 장부 — 단계마다 "큐에 세운 시각"과 "워커가 처음 꺼낸 시각" 두 컬럼으로 단위의 자리를 가른다.
//   큐 밖 대기  둘 다 NULL            큐에서 대기  세운 시각만 있음            처리 중  둘 다 있음
// 큐(SQS)를 직접 보지 않는다 — "큐에 서 있다"는 "세웠다고 적었고 꺼냈다는 기록이 없다"는 장부상의 판단이다.
// 구버전이 넣은 단위는 둘 다 NULL 인데 메시지는 이미 큐에 있다 — 꺼낼 때 두 시각을 함께 채워 다시 세우지 않는다.
@Repository
public class FairReleaseRepository {

    // 단계 — 그 단계 큐에 설 자격이 있는 상태와, 두 시각 컬럼, 먼저 세울 순서
    public enum Stage {
        PREPARE("generation_chunking", "chunking_id", "PREPARING", "published_at", "started_at",
                "created_at, chunking_id"),
        TRANSCRIBE("generation_window", "window_id", "PENDING", "published_at", "started_at",
                "created_at, file_id, window_index"),
        CONCEPT("generation_chunk", "chunk_id", "PENDING", "published_at", "started_at",
                "created_at, file_id, seq"),
        GENERATE("generation_batch", "batch_id", "PENDING", "published_at", "started_at",
                "created_at, batch_index, batch_id"),
        FILTER("generation_batch", "batch_id", "GENERATED", "filter_published_at", "filter_started_at",
                "created_at, batch_index, batch_id");

        private final String table;
        private final String idColumn;
        private final String status;
        private final String published;
        private final String started;
        private final String order;

        Stage(String table, String idColumn, String status, String published, String started, String order) {
            this.table = table;
            this.idColumn = idColumn;
            this.status = status;
            this.published = published;
            this.started = started;
            this.order = order;
        }

        // 큐 밖에서 기다리는 단위 — 세운 적도 꺼낸 적도 없다
        private String held() {
            return "status = '" + status + "' AND " + published + " IS NULL AND " + started + " IS NULL";
        }

        // 큐에서 기다리는 단위 — 세웠고 아직 아무도 안 꺼냈다
        private String inLine() {
            return "status = '" + status + "' AND " + published + " IS NOT NULL AND " + started + " IS NULL";
        }

        // 정체 감시가 이 (테이블, 상태)의 멈춘 단위를 찾을 때 붙이는 조건 — 큐 밖에서 차례를 기다리는 단위는 멈춘 게 아니다
        static String stalledFilter(String table, String status) {
            for (Stage stage : values()) {
                if (stage.table.equals(table) && stage.status.equals(status)) {
                    return " AND " + stage.published + " IS NOT NULL";
                }
            }
            return "";
        }
    }

    // 세운 단위 — 메시지를 만들 ID 들
    public record Unit(String id, String jobId, String fileId) {
    }

    @PersistenceContext
    private EntityManager entityManager;

    // 이 퀴즈 생성 작업에서 큐에 서 있는 단위가 inLine 개보다 적으면, 큐 밖 단위를 먼저 만든 순서로 모자란 만큼 세운 것으로
    // 표시하고 돌려준다 — 호출자가 커밋 뒤 메시지를 낸다. inLine 이 0 이하면 큐 밖 단위를 전부 세운다.
    // 동시에 불리면 SKIP LOCKED 로 서로 다른 단위를 집어 잠깐 inLine 을 넘을 수 있다 — 다음 호출이 세우지 않아 다시 줄어든다
    @Transactional
    @SuppressWarnings("unchecked")
    public List<Unit> release(Stage stage, String jobId, int inLine) {
        int room = Integer.MAX_VALUE;
        if (inLine > 0) {
            Number waiting = (Number) entityManager.createNativeQuery("SELECT COUNT(*) FROM " + stage.table
                            + " WHERE job_id = :jobId AND " + stage.inLine())
                    .setParameter("jobId", jobId)
                    .getSingleResult();
            room = inLine - waiting.intValue();
            if (room <= 0) {
                return List.of();
            }
        }
        List<Object[]> rows = entityManager.createNativeQuery("SELECT " + stage.idColumn + ", job_id, file_id FROM "
                        + stage.table + " WHERE job_id = :jobId AND " + stage.held() + " ORDER BY " + stage.order
                        + " LIMIT :room FOR UPDATE SKIP LOCKED")
                .setParameter("jobId", jobId)
                .setParameter("room", room)
                .getResultList();
        Instant now = Instant.now();
        return rows.stream().map(FairReleaseRepository::toUnit)
                .filter(unit -> entityManager.createNativeQuery("UPDATE " + stage.table + " SET " + stage.published
                                + " = :now, updated_at = :now WHERE " + stage.idColumn + " = :id AND " + stage.held())
                        .setParameter("now", now)
                        .setParameter("id", unit.id())
                        .executeUpdate() == 1)
                .toList();
    }

    // 워커가 단위를 처음 꺼냈다 — 이 호출이 처음이면 큐에서 기다린 시간(구버전이 세운 단위는 0), 아니면 비어 있음.
    // updated_at 도 올려 정체 감시 시계를 꺼낸 때부터 다시 돌린다
    @Transactional
    public Optional<Duration> markStarted(Stage stage, String id) {
        int updated = entityManager.createNativeQuery("UPDATE " + stage.table + " SET " + stage.started + " = :now, "
                        + stage.published + " = COALESCE(" + stage.published + ", :now), updated_at = :now WHERE "
                        + stage.idColumn + " = :id AND status = '" + stage.status + "' AND " + stage.started + " IS NULL")
                .setParameter("now", Instant.now())
                .setParameter("id", id)
                .executeUpdate();
        if (updated != 1) {
            return Optional.empty();
        }
        Number micros = (Number) entityManager.createNativeQuery("SELECT TIMESTAMPDIFF(MICROSECOND, " + stage.published
                        + ", " + stage.started + ") FROM " + stage.table + " WHERE " + stage.idColumn + " = :id")
                .setParameter("id", id)
                .getSingleResult();
        return Optional.of(Duration.ofNanos(Math.max(0, micros.longValue()) * 1_000));
    }

    // 이 퀴즈 생성 작업에서 큐에 서 있는 것으로 적힌 단위 — 커밋 뒤 발행이 유실됐을 수 있을 때 메시지를 다시 내는 데 쓴다
    @SuppressWarnings("unchecked")
    public List<Unit> inLine(Stage stage, String jobId) {
        List<Object[]> rows = entityManager.createNativeQuery("SELECT " + stage.idColumn + ", job_id, file_id FROM "
                        + stage.table + " WHERE job_id = :jobId AND " + stage.inLine())
                .setParameter("jobId", jobId)
                .getResultList();
        return rows.stream().map(FairReleaseRepository::toUnit).toList();
    }

    // 큐 밖에서 기다리는 단위가 남은 퀴즈 생성 작업 — 정체 감시가 끊긴 내보내기를 잇는 데 쓴다
    @SuppressWarnings("unchecked")
    public List<String> jobsWithHeld(Stage stage, int limit) {
        List<Object> rows = entityManager.createNativeQuery("SELECT DISTINCT job_id FROM " + stage.table + " WHERE "
                        + stage.held() + " LIMIT :limit")
                .setParameter("limit", limit)
                .getResultList();
        return rows.stream().map(Object::toString).toList();
    }

    private static Unit toUnit(Object[] row) {
        return new Unit(row[0].toString(), row[1].toString(), row[2].toString());
    }
}
