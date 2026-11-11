package kr.moondeuk.api.review;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.reviewlog.domain.ReviewSource;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 폴더 큐의 퀴즈별 solvedInCycle — "이번 회독에 풀었는가"를 cycleSolvedCount(DEV-682)와 같은 창·같은 기준으로 판정한다.
// 클라가 로컬 회독 진행(기기 메모)을 잃어도(로그아웃·재설치·기기 교차) 서버 기록으로 이어풀기를 복원하기 위한 필드.
class FolderQueueSolvedInCycleApiTest extends AbstractApiIntegrationTest {

    static final Instant DAY1 = Instant.parse("2026-10-06T01:00:00Z");
    static final Instant DAY2 = Instant.parse("2026-10-07T01:00:00Z");
    static final Instant DAY3 = Instant.parse("2026-10-08T01:00:00Z");
    static final Instant DAY4 = Instant.parse("2026-10-09T01:00:00Z");

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    FolderReportRepository folderReportRepository;

    @Autowired
    ReviewLogRepository reviewLogRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void 이번_회독에_attempt한_퀴즈만_solvedInCycle_true() throws Exception {
        String token = login("sub-queue-solved-basic");
        QuizFolder folder = seedFolder(subjectOf(token), 3);
        saveCycleLog(quizId(folder, 0), DAY1);
        saveCycleLog(quizId(folder, 0), DAY2);   // 같은 퀴즈 두 번 — 중복 아님
        saveCycleLog(quizId(folder, 2), DAY3);

        queue(token, folder.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quizzes.length()").value(3))
                .andExpect(jsonPath("$.quizzes[?(@.quizId == '%s')].solvedInCycle".formatted(quizId(folder, 0))).value(true))
                .andExpect(jsonPath("$.quizzes[?(@.quizId == '%s')].solvedInCycle".formatted(quizId(folder, 1))).value(false))
                .andExpect(jsonPath("$.quizzes[?(@.quizId == '%s')].solvedInCycle".formatted(quizId(folder, 2))).value(true));
    }

    @Test
    void 직전_회독_완료_이전_풀이는_false() throws Exception {
        String token = login("sub-queue-solved-prev");
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        saveCycleLog(quizId(folder, 0), DAY1);
        saveCycleLog(quizId(folder, 1), DAY1);
        folderReportRepository.save(FolderReport.start(folder.getId(), 1, DAY1).complete(DAY2));
        saveCycleLog(quizId(folder, 0), DAY2);   // completedAt 과 같은 시각 = 직전 회독 몫(하한 exclusive)
        saveCycleLog(quizId(folder, 1), DAY3);

        queue(token, folder.getId())
                .andExpect(jsonPath("$.quizzes[?(@.quizId == '%s')].solvedInCycle".formatted(quizId(folder, 0))).value(false))
                .andExpect(jsonPath("$.quizzes[?(@.quizId == '%s')].solvedInCycle".formatted(quizId(folder, 1))).value(true));
    }

    @Test
    void 재생성_이후_풀이만_true() throws Exception {
        String token = login("sub-queue-solved-regen");
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        folderReportRepository.save(FolderReport.start(folder.getId(), 1, DAY1).complete(DAY1));
        saveCycleLog(quizId(folder, 0), DAY2);
        jdbcTemplate.update("UPDATE quiz_folder SET regenerated_at = ? WHERE folder_id = ?",
                LocalDateTime.ofInstant(DAY3, ZoneOffset.UTC), folder.getId());
        saveCycleLog(quizId(folder, 1), DAY4);

        queue(token, folder.getId())
                .andExpect(jsonPath("$.quizzes[?(@.quizId == '%s')].solvedInCycle".formatted(quizId(folder, 0))).value(false))
                .andExpect(jsonPath("$.quizzes[?(@.quizId == '%s')].solvedInCycle".formatted(quizId(folder, 1))).value(true));
    }

    @Test
    void source_null_구채점은_false() throws Exception {
        String token = login("sub-queue-solved-legacy");
        QuizFolder folder = seedFolder(subjectOf(token), 1);
        saveLegacyLog(quizId(folder, 0), DAY1);

        queue(token, folder.getId())
                .andExpect(jsonPath("$.quizzes[0].solvedInCycle").value(false));
    }

    @Test
    void 풀이없는_폴더는_전부_false() throws Exception {
        String token = login("sub-queue-solved-none");
        QuizFolder folder = seedFolder(subjectOf(token), 2);

        queue(token, folder.getId())
                .andExpect(jsonPath("$.quizzes[0].solvedInCycle").value(false))
                .andExpect(jsonPath("$.quizzes[1].solvedInCycle").value(false));
    }

    @Test
    void 리포트도_재생성도_없는_폴더는_전체_풀이_기준() throws Exception {
        String token = login("sub-queue-solved-first");
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        saveCycleLog(quizId(folder, 1), DAY1);   // 첫 회독 — 창 하한 EPOCH

        queue(token, folder.getId())
                .andExpect(jsonPath("$.quizzes[?(@.quizId == '%s')].solvedInCycle".formatted(quizId(folder, 0))).value(false))
                .andExpect(jsonPath("$.quizzes[?(@.quizId == '%s')].solvedInCycle".formatted(quizId(folder, 1))).value(true));
    }

    private QuizFolder seedFolder(String memberId, int quizCount) {
        List<QuizCommand> commands = new ArrayList<>();
        for (int i = 0; i < quizCount; i++) {
            commands.add(new QuizCommand("질문" + i, "정답" + i,
                    List.of("정답" + i, "오답" + i + "-1", "오답" + i + "-2", "오답" + i + "-3")));
        }
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더", commands).folder();
        quizFolderRepository.save(folder);
        return folder;
    }

    private static String quizId(QuizFolder folder, int index) {
        return folder.getQuizzes().get(index).getId();
    }

    private void saveCycleLog(String quizId, Instant reviewedAt) {
        reviewLogRepository.save(ReviewLog.reconstitute(UUID.randomUUID().toString(), quizId, Grade.GOOD,
                0, reviewedAt, null, ReviewSource.APP));
    }

    private void saveLegacyLog(String quizId, Instant reviewedAt) {
        reviewLogRepository.save(ReviewLog.reconstitute(UUID.randomUUID().toString(), quizId, Grade.GOOD,
                0, reviewedAt, null, null));
    }

    private ResultActions queue(String token, String folderId) throws Exception {
        return mockMvc.perform(get("/api/reviews/folders/" + folderId + "/queue")
                .header("Authorization", "Bearer " + token));
    }
}
