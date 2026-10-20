package kr.moondeuk.api.review.report;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.application.FolderReportTracker;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// DEV-631: 회독 완료 판정 — 회독 시작 이후 폴더의 (삭제 안 된) 모든 퀴즈가 1회 이상 풀리면
// folder_report가 완료된다. 판정은 채점 커밋 뒤 별도 트랜잭션(FolderReportTracker)에서 돈다.
class FolderReportCompletionApiTest extends AbstractApiIntegrationTest {

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    ReviewCardRepository reviewCardRepository;

    @Autowired
    FolderReportRepository folderReportRepository;

    @Autowired
    FolderReportTracker folderReportTracker;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Value("${app.report.launch-at}")
    String launchAt;

    @Test
    void 회독_시작_이후_폴더의_모든_퀴즈가_풀리면_folder_report가_생성된다() throws Exception {
        String token = login("sub-cycle-complete");
        QuizFolder folder = seedFolder(subjectOf(token), 2);

        grade(token, folder.getQuizzes().get(0).getId());
        grade(token, folder.getQuizzes().get(1).getId());

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT cycle_no, completed_at FROM folder_report WHERE folder_id = ?", folder.getId());
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("cycle_no")).isEqualTo(1);
        assertThat(rows.get(0).get("completed_at")).isNotNull();
    }

    @Test
    void 일부_퀴즈만_풀리면_리포트가_생성되지_않는다() throws Exception {
        String token = login("sub-cycle-partial");
        QuizFolder folder = seedFolder(subjectOf(token), 2);

        grade(token, folder.getQuizzes().get(0).getId());

        Integer completed = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM folder_report WHERE folder_id = ? AND completed_at IS NOT NULL",
                Integer.class, folder.getId());
        assertThat(completed).isZero();
    }

    @Test
    void 회독_중_삭제된_퀴즈는_완료_판정에_요구되지_않는다() throws Exception {
        String token = login("sub-cycle-deleted");
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        jdbcTemplate.update("UPDATE quiz SET is_deleted = 1 WHERE quiz_id = ?",
                folder.getQuizzes().get(1).getId());

        grade(token, folder.getQuizzes().get(0).getId());

        Integer completed = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM folder_report WHERE folder_id = ? AND completed_at IS NOT NULL",
                Integer.class, folder.getId());
        assertThat(completed).isEqualTo(1);
    }

    @Test
    void 퀴즈가_없는_폴더는_판정하지_않는다() throws Exception {
        String token = login("sub-cycle-empty");
        QuizFolder folder = seedFolder(subjectOf(token), 1);
        String quizId = folder.getQuizzes().get(0).getId();
        jdbcTemplate.update("UPDATE quiz SET is_deleted = 1 WHERE quiz_id = ?", quizId);

        folderReportTracker.track(quizId);

        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM folder_report WHERE folder_id = ?", Integer.class, folder.getId());
        assertThat(rows).isZero();
    }

    @Test
    void 직전_리포트가_있으면_그_완료_시각이_기간_시작이다() throws Exception {
        String token = login("sub-cycle-chain");
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        Instant firstCompletedAt = Instant.parse("2026-10-10T03:00:00Z");
        folderReportRepository.save(FolderReport
                .start(folder.getId(), 1, Instant.parse("2026-10-01T00:00:00Z"))
                .complete(firstCompletedAt));

        grade(token, folder.getQuizzes().get(0).getId());

        FolderReport inProgress = folderReportRepository.findInProgress(folder.getId()).orElseThrow();
        assertThat(inProgress.getCycleNo()).isEqualTo(2);
        assertThat(inProgress.getPeriodStart()).isEqualTo(firstCompletedAt);
    }

    @Test
    void 직전_리포트가_없으면_기능_출시_시각이_기간_시작이다() throws Exception {
        String token = login("sub-cycle-launch");
        QuizFolder folder = seedFolder(subjectOf(token), 2);

        grade(token, folder.getQuizzes().get(0).getId());

        FolderReport inProgress = folderReportRepository.findInProgress(folder.getId()).orElseThrow();
        assertThat(inProgress.getPeriodStart()).isEqualTo(Instant.parse(launchAt));
    }

    private QuizFolder seedFolder(String memberId, int quizCount) {
        List<QuizCommand> commands = new java.util.ArrayList<>();
        for (int i = 0; i < quizCount; i++) {
            commands.add(new QuizCommand("질문" + i, "정답" + i,
                    List.of("정답" + i, "오답" + i + "-1", "오답" + i + "-2", "오답" + i + "-3")));
        }
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더", commands).folder();
        quizFolderRepository.save(folder);
        folder.getQuizzes().forEach(quiz -> reviewCardRepository.save(ReviewCard.reconstitute(
                quiz.getId(), null, null, ReviewCardState.LEARNING,
                Instant.now().minus(1, ChronoUnit.DAYS), null)));
        return folder;
    }

    // 회독 풀이(attempt)로 채점 — 구채점(complete)은 완료 판정에 세지 않는다(DEV-649)
    private void grade(String token, String quizId) throws Exception {
        mockMvc.perform(post("/api/reviews/cards/" + quizId + "/attempt")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grade\":\"GOOD\",\"source\":\"APP\"}"))
                .andExpect(status().isNoContent());
    }
}
