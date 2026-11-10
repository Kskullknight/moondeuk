package kr.moondeuk.api.review.report.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import kr.moondeuk.api.review.quiz.repository.EvidencePagesConverter;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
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

    /** 한 퀴즈의 기간 내 풀이 1건 — 마지막 풀이가 정답 여부를 정하므로 호출부가 최신만 남긴다.
     *  evidencePages·sourceName(DEV-676)은 quiz 저장값 그대로 — 쪽수는 null(정보 없음)/빈 목록(쪽 개념 없는 자료)/목록. */
    public record SolvedQuizRow(String quizId, String topicId, String conceptId, String question,
                                int answerNumber, String evidenceSentence, String grade,
                                String selectedChoice, Instant reviewedAt,
                                List<Integer> evidencePages, String sourceName) {
    }

    /** 기간 내 풀이(시간 오름차순)에서 퀴즈별 마지막 풀이만 남긴다 — 입력 순서(첫 등장 순)를 유지. */
    public static Map<String, SolvedQuizRow> lastByQuiz(List<SolvedQuizRow> rows) {
        Map<String, SolvedQuizRow> lastByQuiz = new LinkedHashMap<>();
        rows.forEach(row -> lastByQuiz.put(row.quizId(), row));
        return lastByQuiz;
    }

    /** 퀴즈별 마지막 풀이 중 개념이 있는 오답(AGAIN)이 하나라도 있는가 — 재생성할 약점 개념 존재 여부. */
    public static boolean hasWeakConcept(Collection<SolvedQuizRow> lastByQuiz) {
        return lastByQuiz.stream().anyMatch(row -> row.conceptId() != null && "AGAIN".equals(row.grade()));
    }

    public String folderIdOfQuiz(String quizId) {
        @SuppressWarnings("unchecked")
        List<String> ids = entityManager
                .createNativeQuery("SELECT folder_id FROM quiz WHERE quiz_id = :quizId")
                .setParameter("quizId", quizId)
                .getResultList();
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** 큐 경로가 아직 문항을 붙이는 중인 폴더인가(DEV-694, quiz_folder.generating_job_id). */
    public boolean isGenerating(String folderId) {
        Number count = (Number) entityManager
                .createNativeQuery("SELECT COUNT(*) FROM quiz_folder WHERE folder_id = :folderId "
                        + "AND generating_job_id IS NOT NULL")
                .setParameter("folderId", folderId)
                .getSingleResult();
        return count.intValue() > 0;
    }

    /** 완료 판정 분모 — 현재 폴더에 존재하는(삭제 안 된) 퀴즈 수. */
    public int countCurrentQuizzes(String folderId) {
        Number count = (Number) entityManager
                .createNativeQuery("SELECT COUNT(*) FROM quiz WHERE folder_id = :folderId AND is_deleted = 0")
                .setParameter("folderId", folderId)
                .getSingleResult();
        return count.intValue();
    }

    /** 재생성 목표 문항 수 N(DEV-634) — 현재 폴더의 삭제 안 된·개념 있는 퀴즈 수. 개념 없는 구 퀴즈는 교체 대상이 아니라 빠진다. */
    public int countCurrentConceptQuizzes(String folderId) {
        Number count = (Number) entityManager
                .createNativeQuery("SELECT COUNT(*) FROM quiz "
                        + "WHERE folder_id = :folderId AND is_deleted = 0 AND concept_id IS NOT NULL")
                .setParameter("folderId", folderId)
                .getSingleResult();
        return count.intValue();
    }

    /** 개념·채점 결과별 누적 회독 풀이 수(DEV-634 슬롯 배분 타이브레이크). */
    public record ConceptGradeCount(String conceptId, String grade, long count) {
    }

    /** 폴더 개념별 누적 회독 풀이 수 — 전체 기간, 삭제 표시 퀴즈 포함(재생성 전 세트의 풀이도 그 개념의 이력이다). */
    public List<ConceptGradeCount> conceptGradeCounts(String folderId) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager
                .createNativeQuery("SELECT q.concept_id, rl.grade, COUNT(*) FROM review_log rl "
                        + "JOIN quiz q ON q.quiz_id = rl.quiz_id "
                        + "WHERE q.folder_id = :folderId AND q.concept_id IS NOT NULL AND rl.source IS NOT NULL "
                        + "GROUP BY q.concept_id, rl.grade")
                .setParameter("folderId", folderId)
                .getResultList();
        return rows.stream()
                .map(row -> new ConceptGradeCount((String) row[0], (String) row[1], ((Number) row[2]).longValue()))
                .toList();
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

    /** 퀴즈별 마지막 회독 풀이 시각(DEV-682) — 폴더마다 창 하한이 달라 SQL 대신 호출부가 하한과 비교한다. */
    public record LastCycleSolve(String folderId, String quizId, Instant lastSolvedAt) {
    }

    /** 여러 폴더의 (삭제 안 된) 퀴즈별 마지막 회독 풀이 — countSolvedSince 와 같은 기준을 한 쿼리로.
     *  "창 하한 이후 1회 이상 풀림" ⇔ "마지막 풀이 > 하한" 이라 폴더별 하한을 몰라도 한 번에 읽는다. */
    public List<LastCycleSolve> lastCycleSolvesByQuiz(Collection<String> folderIds) {
        if (folderIds.isEmpty()) {
            return List.of();
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager
                .createNativeQuery("SELECT q.folder_id, rl.quiz_id, MAX(rl.reviewed_at) FROM review_log rl "
                        + "JOIN quiz q ON q.quiz_id = rl.quiz_id "
                        + "WHERE q.folder_id IN (:folderIds) AND q.is_deleted = 0 AND rl.source IS NOT NULL "
                        + "GROUP BY q.folder_id, rl.quiz_id")
                .setParameter("folderIds", folderIds)
                .getResultList();
        return rows.stream()
                .map(row -> new LastCycleSolve((String) row[0], (String) row[1], toInstant(row[2])))
                .toList();
    }

    /** 폴더별 마지막 풀이 시각(DEV-682) — 회독 풀이·구채점(source IS NULL)을 가리지 않고, 삭제 표시 퀴즈도 포함한다
     *  (그 시각에 풀었다는 사실은 퀴즈가 지워져도 바뀌지 않는다). 풀이가 없는 폴더는 빠진다. */
    public Map<String, Instant> lastSolvedAtByFolder(Collection<String> folderIds) {
        if (folderIds.isEmpty()) {
            return Map.of();
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager
                .createNativeQuery("SELECT q.folder_id, MAX(rl.reviewed_at) FROM review_log rl "
                        + "JOIN quiz q ON q.quiz_id = rl.quiz_id "
                        + "WHERE q.folder_id IN (:folderIds) GROUP BY q.folder_id")
                .setParameter("folderIds", folderIds)
                .getResultList();
        return rows.stream().collect(Collectors.toMap(row -> (String) row[0], row -> toInstant(row[1])));
    }

    /** 폴더별 현재 regenerated_at(DEV-682) — 재생성된 적 없는 폴더는 빠진다. */
    public Map<String, Instant> regeneratedAtByFolder(Collection<String> folderIds) {
        if (folderIds.isEmpty()) {
            return Map.of();
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager
                .createNativeQuery("SELECT folder_id, regenerated_at FROM quiz_folder "
                        + "WHERE folder_id IN (:folderIds) AND regenerated_at IS NOT NULL")
                .setParameter("folderIds", folderIds)
                .getResultList();
        return rows.stream().collect(Collectors.toMap(row -> (String) row[0], row -> toInstant(row[1])));
    }

    /** 기간 내 회독 풀이 전부(시간 오름차순) — 서비스가 퀴즈별 마지막 풀이만 남겨 집계한다.
     *  구채점(source IS NULL) 제외는 countSolvedSince 와 같은 기준(DEV-649). */
    public List<SolvedQuizRow> solvedInWindow(String folderId, Instant from, Instant to) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager
                .createNativeQuery("SELECT rl.quiz_id, q.topic_id, q.concept_id, q.question, "
                        + "q.answer_number, q.evidence_sentence, rl.grade, rl.selected_choice, rl.reviewed_at, "
                        + "q.evidence_pages, q.source_name "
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
                        (String) row[7], toInstant(row[8]),
                        EvidencePagesConverter.toPages((String) row[9]), (String) row[10]))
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
