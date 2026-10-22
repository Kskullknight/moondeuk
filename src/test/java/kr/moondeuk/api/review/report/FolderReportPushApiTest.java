package kr.moondeuk.api.review.report;

import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.RecordingReminderSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// DEV-632: 바퀴가 완료되면(folder_report 완료) 폴더 주인에게 리포트 딥링크 푸시를 한 번 보낸다.
// 테스트 컨텍스트는 @Async 를 요청 스레드에서 돌리므로(ApiTestConfig) 채점 응답 직후 발송이 관찰된다.
class FolderReportPushApiTest extends AbstractApiIntegrationTest {

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    ReviewCardRepository reviewCardRepository;

    @Autowired
    FolderReportRepository folderReportRepository;

    @Autowired
    RecordingReminderSender recordingSender;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetSender() {
        recordingSender.reset();
    }

    @Test
    void 마지막_퀴즈를_풀어_바퀴가_완료되면_알림을_한번_보낸다() throws Exception {
        String token = memberWithFcmToken();
        String memberId = subjectOf(token);
        QuizFolder folder = seedFolder(memberId, 2);

        grade(token, folder.getQuizzes().get(0).getId());
        grade(token, folder.getQuizzes().get(1).getId());

        assertThat(recordingSender.sendCountTo(memberId)).isEqualTo(1);
        ReminderMessage message = recordingSender.lastMessageTo(memberId);
        String reportId = jdbcTemplate.queryForObject(
                "SELECT report_id FROM folder_report WHERE folder_id = ?", String.class, folder.getId());
        assertThat(message.deeplinkType()).isEqualTo("report_ready");
        assertThat(message.extras())
                .containsEntry("folderId", folder.getId())
                .containsEntry("reportId", reportId);
    }

    @Test
    void 바퀴가_완료되지_않은_채점은_알림을_보내지_않는다() throws Exception {
        String token = memberWithFcmToken();
        String memberId = subjectOf(token);
        QuizFolder folder = seedFolder(memberId, 2);

        grade(token, folder.getQuizzes().get(0).getId());

        assertThat(recordingSender.sendCountTo(memberId)).isZero();
    }

    @Test
    void 완료된_바퀴에서_더_풀어도_알림을_다시_보내지_않는다() throws Exception {
        String token = memberWithFcmToken();
        String memberId = subjectOf(token);
        QuizFolder folder = seedFolder(memberId, 2);

        grade(token, folder.getQuizzes().get(0).getId());
        grade(token, folder.getQuizzes().get(1).getId());
        grade(token, folder.getQuizzes().get(0).getId());

        assertThat(recordingSender.sendCountTo(memberId)).isEqualTo(1);
    }

    @Test
    void 이미_완료된_리포트에_다시_완료를_시도하면_false를_돌려준다() {
        FolderReport report = folderReportRepository.save(
                FolderReport.start(UUID.randomUUID().toString(), 1, Instant.parse("2026-10-01T00:00:00Z")));

        boolean first = folderReportRepository.completeIfInProgress(report.getId(), Instant.parse("2026-10-02T00:00:00Z"));
        boolean second = folderReportRepository.completeIfInProgress(report.getId(), Instant.parse("2026-10-03T00:00:00Z"));

        assertThat(first).isTrue();
        assertThat(second).isFalse();
        assertThat(folderReportRepository.findById(report.getId()).orElseThrow().getCompletedAt())
                .isEqualTo(Instant.parse("2026-10-02T00:00:00Z"));
    }

    @Test
    void 알림_발송이_실패해도_채점은_204로_성공하고_리포트는_완료된다() throws Exception {
        String token = memberWithFcmToken();
        String memberId = subjectOf(token);
        QuizFolder folder = seedFolder(memberId, 1);
        recordingSender.failFor(memberId);

        grade(token, folder.getQuizzes().get(0).getId());

        Integer completed = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM folder_report WHERE folder_id = ? AND completed_at IS NOT NULL",
                Integer.class, folder.getId());
        assertThat(completed).isEqualTo(1);
    }

    private String memberWithFcmToken() throws Exception {
        String token = login("report-push-" + UUID.randomUUID());
        mockMvc.perform(post("/api/push/tokens")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"platform\":\"ANDROID\",\"kind\":\"FCM\",\"token\":\"tok-"
                                + UUID.randomUUID() + "\"}"))
                .andExpect(status().isNoContent());
        return token;
    }

    private QuizFolder seedFolder(String memberId, int quizCount) {
        List<QuizCommand> commands = new ArrayList<>();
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

    private void grade(String token, String quizId) throws Exception {
        mockMvc.perform(post("/api/reviews/cards/" + quizId + "/attempt")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grade\":\"GOOD\",\"source\":\"APP\"}"))
                .andExpect(status().isNoContent());
    }
}
