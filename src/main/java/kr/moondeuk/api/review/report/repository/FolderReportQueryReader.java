package kr.moondeuk.api.review.report.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

// 리포트 집계 전용 읽기 모델(DEV-631). 리포트는 payload를 저장하지 않으므로 열 때마다
// 기간 내 review_log를 퀴즈 메타와 함께 읽어 서비스가 계산한다. 삭제 표시 퀴즈도 포함한다
// (풀이 당시 기록 보존) — 완료 판정 카운트만 삭제를 제외한다.
// JdbcTemplate 대신 EntityManager 네이티브 쿼리를 쓴다 — 요청의 OSIV EntityManager가 쥔
// 커넥션을 재사용해, 한 요청이 커넥션 2개를 겹쳐 쥐는 풀 교착(DEV-609 교훈)을 피한다.
@Repository
public class FolderReportQueryReader {

    @PersistenceContext
    private EntityManager entityManager;

    /** 한 퀴즈의 기간 내 풀이 1건 — 마지막 풀이가 정답 여부를 정하므로 호출부가 최신만 남긴다. */
    public record SolvedQuizRow(String quizId, String topicId, String conceptId, String question,
                                int answerNumber, String evidenceSentence, String grade,
                                String selectedChoice, Instant reviewedAt) {
    }

    public String folderIdOfQuiz(String quizId) {
        @SuppressWarnings("unchecked")
        List<String> ids = entityManager
                .createNativeQuery("SELECT folder_id FROM quiz WHERE quiz_id = :quizId")
                .setParameter("quizId", quizId)
                .getResultList();
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** 회원의 계정 첫 리포트(DEV-671) — 가장 먼저 완료된 회독, 동률은 report_id 순. 완료된 리포트가 없으면 empty.
     *  삭제된 폴더도 포함한다(폴더를 지워 무료 전체 열람을 다시 얻는 우회 방지). */
    public Optional<String> firstCompletedReportId(String memberId) {
        @SuppressWarnings("unchecked")
        List<String> ids = entityManager
                .createNativeQuery("SELECT fr.report_id FROM folder_report fr "
                        + "JOIN quiz_folder f ON f.folder_id = fr.folder_id "
                        + "WHERE f.member_id = :memberId AND fr.completed_at IS NOT NULL "
                        + "ORDER BY fr.completed_at, fr.report_id LIMIT 1")
                .setParameter("memberId", memberId)
                .getResultList();
        return ids.stream().findFirst();
    }

    /** 완료 판정 분모 — 현재 폴더에 존재하는(삭제 안 된) 퀴즈 수. */
    public int countCurrentQuizzes(String folderId) {
        Number count = (Number) entityManager
                .createNativeQuery("SELECT COUNT(*) FROM quiz WHERE folder_id = :folderId AND is_deleted = 0")
                .setParameter("folderId", folderId)
                .getSingleResult();
        return count.intValue();
    }

    /** after(exclusive) 이후 폴더의 가장 이른 회독 풀이 시각(DEV-659) — 각 회독의 periodStart.
     *  회독 풀이(source IS NOT NULL)만 보고, 삭제 표시 퀴즈도 포함한다(처음 푼 시각이라 뒤에 지워져도 바뀌지 않는다 —
     *  집계와 같은 기준). 회독 풀이가 없으면 empty. */
    public Optional<Instant> firstSolvedAfter(String folderId, Instant after) {
        Object min = entityManager
                .createNativeQuery("SELECT MIN(rl.reviewed_at) FROM review_log rl "
                        + "JOIN quiz q ON q.quiz_id = rl.quiz_id "
                        + "WHERE q.folder_id = :folderId AND rl.source IS NOT NULL AND rl.reviewed_at > :after")
                .setParameter("folderId", folderId)
                .setParameter("after", utcWallClock(after))
                .getSingleResult();
        return min == null ? Optional.empty() : Optional.of(toInstant(min));
    }

    /** 완료 판정 분자 — 회독 시작 이후 회독 풀이로 1회 이상 풀린(삭제 안 된) 퀴즈 수.
     *  source IS NOT NULL = 회독 풀이(attempt) 기록(DEV-649) — FSRS 시절 구채점(complete)은
     *  source 없이 저장돼 제외된다. 섞으면 랩 밖 기록이 조기 완료·정오 오염을 일으킨다. */
    public int countSolvedSince(String folderId, Instant periodStart) {
        Number count = (Number) entityManager
                .createNativeQuery("SELECT COUNT(DISTINCT rl.quiz_id) FROM review_log rl "
                        + "JOIN quiz q ON q.quiz_id = rl.quiz_id "
                        // 시작 경계는 exclusive — from = 직전 completedAt 이라 같은 시각 행은 직전 회독 몫
                        + "WHERE q.folder_id = :folderId AND q.is_deleted = 0 "
                        + "AND rl.source IS NOT NULL AND rl.reviewed_at > :from")
                .setParameter("folderId", folderId)
                .setParameter("from", utcWallClock(periodStart))
                .getSingleResult();
        return count.intValue();
    }

    /** 기간 내 회독 풀이 전부(시간 오름차순) — 서비스가 퀴즈별 마지막 풀이만 남겨 집계한다.
     *  구채점(source IS NULL) 제외는 countSolvedSince 와 같은 기준(DEV-649). */
    public List<SolvedQuizRow> solvedInWindow(String folderId, Instant from, Instant to) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager
                .createNativeQuery("SELECT rl.quiz_id, q.topic_id, q.concept_id, q.question, "
                        + "q.answer_number, q.evidence_sentence, rl.grade, rl.selected_choice, rl.reviewed_at "
                        + "FROM review_log rl JOIN quiz q ON q.quiz_id = rl.quiz_id "
                        + "WHERE q.folder_id = :folderId AND rl.source IS NOT NULL "
                        + "AND rl.reviewed_at > :from AND rl.reviewed_at <= :to "
                        + "ORDER BY rl.reviewed_at, rl.id")
                .setParameter("folderId", folderId)
                .setParameter("from", utcWallClock(from))
                .setParameter("to", utcWallClock(to))
                .getResultList();
        return rows.stream().map(row -> new SolvedQuizRow(
                        (String) row[0], (String) row[1], (String) row[2], (String) row[3],
                        ((Number) row[4]).intValue(), (String) row[5], (String) row[6],
                        (String) row[7], toInstant(row[8])))
                .toList();
    }

    // 파라미터도 UTC 벽시계로 바인딩한다 — Timestamp.from(Instant)은 JVM 기본 타임존으로
    // 직렬화돼 KST 환경(로컬 테스트)에서 +9h 쉬프트된 비교가 된다. 저장값이 UTC 벽시계이므로
    // LocalDateTime(UTC)으로 맞춘다.
    private static java.time.LocalDateTime utcWallClock(Instant instant) {
        return java.time.LocalDateTime.ofInstant(instant, java.time.ZoneOffset.UTC);
    }

    // Hibernate 6 네이티브 쿼리는 timestamp 컬럼을 UTC 벽시계(LocalDateTime)로 돌려준다.
    private static Instant toInstant(Object column) {
        if (column instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return ((java.time.LocalDateTime) column).toInstant(java.time.ZoneOffset.UTC);
    }

    /** 약점 카드 선지 전문 — 삭제 표시 퀴즈도 보기를 보존하므로 그대로 읽는다. */
    public Map<String, List<String>> choicesOf(List<String> quizIds) {
        if (quizIds.isEmpty()) {
            return Map.of();
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager
                .createNativeQuery("SELECT quiz_id, choice FROM quiz_choices "
                        + "WHERE quiz_id IN (:quizIds) ORDER BY quiz_id, choice_order")
                .setParameter("quizIds", quizIds)
                .getResultList();
        return rows.stream().collect(Collectors.groupingBy(row -> (String) row[0],
                Collectors.mapping(row -> (String) row[1], Collectors.toList())));
    }
}
