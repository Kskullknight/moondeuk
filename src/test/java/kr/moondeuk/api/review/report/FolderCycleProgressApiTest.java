package kr.moondeuk.api.review.report;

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

import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// DEV-682: 폴더 목록의 회독 진척 — cycleNo·cycleSolvedCount 는 회독 완료 판정(FolderReportTracker)과 같은 창,
// lastSolvedAt 은 회독 풀이·구채점을 가리지 않은 폴더의 마지막 풀이 시각.
class FolderCycleProgressApiTest extends AbstractApiIntegrationTest {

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
    void 회독풀이_안한_폴더는_cycleSolvedCount_0() throws Exception {
        String token = login("sub-cycle-progress-none");
        QuizFolder folder = seedFolder(subjectOf(token), "폴더", 2);
        saveLegacyLog(quizId(folder, 0), DAY1);

        folders(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.folders[0].cycleNo").value(1))
                .andExpect(jsonPath("$.folders[0].cycleSolvedCount").value(0))
                .andExpect(jsonPath("$.folders[0].progress").value(0));
    }

    @Test
    void 이번_회독에_푼_서로다른_퀴즈만_센다() throws Exception {
        String token = login("sub-cycle-progress-distinct");
        QuizFolder folder = seedFolder(subjectOf(token), "폴더", 3);
        folderReportRepository.save(FolderReport.start(folder.getId(), 1, DAY1));
        saveCycleLog(quizId(folder, 0), DAY1);
        saveCycleLog(quizId(folder, 0), DAY2);
        saveCycleLog(quizId(folder, 1), DAY3);

        folders(token)
                .andExpect(jsonPath("$.folders[0].cycleNo").value(1))
                .andExpect(jsonPath("$.folders[0].cycleSolvedCount").value(2));
        folder(token, folder.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cycleNo").value(1))
                .andExpect(jsonPath("$.cycleSolvedCount").value(2))
                .andExpect(jsonPath("$.lastSolvedAt").value(DAY3.toString()));
    }

    @Test
    void 직전_회독_완료_이전_풀이는_세지_않는다() throws Exception {
        String token = login("sub-cycle-progress-prev");
        QuizFolder folder = seedFolder(subjectOf(token), "폴더", 2);
        saveCycleLog(quizId(folder, 0), DAY1);
        saveCycleLog(quizId(folder, 1), DAY1);
        folderReportRepository.save(FolderReport.start(folder.getId(), 1, DAY1).complete(DAY2));
        saveCycleLog(quizId(folder, 0), DAY2);
        saveCycleLog(quizId(folder, 1), DAY3);

        folders(token)
                .andExpect(jsonPath("$.folders[0].cycleNo").value(2))
                .andExpect(jsonPath("$.folders[0].cycleSolvedCount").value(1));
    }

    @Test
    void 재생성_이후_새_세트_풀이만_센다() throws Exception {
        String token = login("sub-cycle-progress-regen");
        QuizFolder folder = seedFolder(subjectOf(token), "폴더", 2);
        folderReportRepository.save(FolderReport.start(folder.getId(), 1, DAY1).complete(DAY1));
        saveCycleLog(quizId(folder, 0), DAY2);
        jdbcTemplate.update("UPDATE quiz_folder SET regenerated_at = ? WHERE folder_id = ?",
                LocalDateTime.ofInstant(DAY3, ZoneOffset.UTC), folder.getId());
        saveCycleLog(quizId(folder, 1), DAY4);

        folders(token)
                .andExpect(jsonPath("$.folders[0].cycleNo").value(2))
                .andExpect(jsonPath("$.folders[0].cycleSolvedCount").value(1));
    }

    @Test
    void 삭제된_퀴즈_풀이는_세지_않는다() throws Exception {
        String token = login("sub-cycle-progress-deleted");
        QuizFolder folder = seedFolder(subjectOf(token), "폴더", 3);
        saveCycleLog(quizId(folder, 0), DAY1);
        saveCycleLog(quizId(folder, 1), DAY2);
        jdbcTemplate.update("UPDATE quiz SET is_deleted = 1 WHERE quiz_id = ?", quizId(folder, 1));

        folders(token)
                .andExpect(jsonPath("$.folders[0].cycleSolvedCount").value(1));
    }

    @Test
    void lastSolvedAt은_회독풀이와_채점중_가장_최근() throws Exception {
        String token = login("sub-cycle-progress-last");
        QuizFolder legacyLatest = seedFolder(subjectOf(token), "구채점이 최근", 2);
        saveCycleLog(quizId(legacyLatest, 0), DAY1);
        saveLegacyLog(quizId(legacyLatest, 1), DAY3);
        QuizFolder cycleLatest = seedFolder(subjectOf(token), "회독이 최근", 2);
        saveLegacyLog(quizId(cycleLatest, 0), DAY2);
        saveCycleLog(quizId(cycleLatest, 1), DAY4);

        folders(token)
                .andExpect(jsonPath("$.folders.length()").value(2))
                .andExpect(jsonPath("$.folders[?(@.folderId == '" + legacyLatest.getId() + "')].lastSolvedAt")
                        .value(contains(DAY3.toString())))
                .andExpect(jsonPath("$.folders[?(@.folderId == '" + cycleLatest.getId() + "')].lastSolvedAt")
                        .value(contains(DAY4.toString())));
    }

    @Test
    void 풀이가_없으면_lastSolvedAt_null() throws Exception {
        String token = login("sub-cycle-progress-null");
        seedFolder(subjectOf(token), "폴더", 2);

        folders(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.folders[0].cycleNo").value(1))
                .andExpect(jsonPath("$.folders[0].lastSolvedAt").doesNotExist());
    }

    @Test
    void 다른_회원_풀이는_섞이지_않는다() throws Exception {
        String token = login("sub-cycle-progress-mine");
        QuizFolder mine = seedFolder(subjectOf(token), "내 폴더", 2);
        String strangerToken = login("sub-cycle-progress-other");
        QuizFolder others = seedFolder(subjectOf(strangerToken), "남의 폴더", 2);
        folderReportRepository.save(FolderReport.start(others.getId(), 1, DAY1).complete(DAY2));
        saveCycleLog(quizId(others, 0), DAY3);
        saveCycleLog(quizId(others, 1), DAY4);

        folders(token)
                .andExpect(jsonPath("$.folders.length()").value(1))
                .andExpect(jsonPath("$.folders[0].folderId").value(mine.getId()))
                .andExpect(jsonPath("$.folders[0].cycleNo").value(1))
                .andExpect(jsonPath("$.folders[0].cycleSolvedCount").value(0))
                .andExpect(jsonPath("$.folders[0].lastSolvedAt").doesNotExist());
        folders(strangerToken)
                .andExpect(jsonPath("$.folders[0].cycleNo").value(2))
                .andExpect(jsonPath("$.folders[0].cycleSolvedCount").value(2))
                .andExpect(jsonPath("$.folders[0].lastSolvedAt").value(DAY4.toString()));
    }

    private QuizFolder seedFolder(String memberId, String name, int quizCount) {
        List<QuizCommand> commands = new ArrayList<>();
        for (int i = 0; i < quizCount; i++) {
            commands.add(new QuizCommand("질문" + i, "정답" + i,
                    List.of("정답" + i, "오답" + i + "-1", "오답" + i + "-2", "오답" + i + "-3")));
        }
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", name, commands).folder();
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

    private ResultActions folders(String token) throws Exception {
        return mockMvc.perform(get("/api/quiz-folders").header("Authorization", "Bearer " + token));
    }

    private ResultActions folder(String token, String folderId) throws Exception {
        return mockMvc.perform(get("/api/quiz-folders/" + folderId).header("Authorization", "Bearer " + token));
    }
}
