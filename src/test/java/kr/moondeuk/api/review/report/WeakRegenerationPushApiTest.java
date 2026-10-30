package kr.moondeuk.api.review.report;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.support.FakeS3ContentReader;
import kr.moondeuk.api.support.RecordingPostHogAnalytics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEV-634 §E·§F-9 생성 완료 푸시 — 잡 SUCCEEDED 시 폴더 주인에게 {@code folder} 딥링크 알림 1회(GENERATE·REGENERATE 각자 문구),
 * FAILED 0회, 수신거부 0회. 테스트 컨텍스트는 @Async 를 요청 스레드에서 돌리므로 응답 직후 발송이 관찰된다.
 */
class WeakRegenerationPushApiTest extends WeakRegenerationApiTestSupport {

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    @Test
    void 재생성_잡이_성공하면_REGENERATE_문구의_folder_푸시를_한_번_보낸다() throws Exception {
        String token = memberWithFcmToken("sub-regen-push-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        Seed seed = seedPremiumFor(token);

        String jobId = regenerateAccepted(token, seed);

        assertThat(recordingSender.sendCountTo(memberId)).isEqualTo(1);
        ReminderMessage message = recordingSender.lastMessageTo(memberId);
        assertThat(message.title()).isEqualTo("🎯 리포트폴더 약점 맞춤 퀴즈 도착!");
        assertThat(message.body()).isEqualTo("틀렸던 개념 위주로 새로 만들었어요. 한 바퀴 더 돌아볼까요?");
        assertThat(message.deeplinkType()).isEqualTo("folder");
        assertThat(message.extras())
                .containsEntry("folderId", seed.folderId())
                .containsEntry("jobId", jobId)
                .doesNotContainKey("reportId");

        assertThat(recordingAnalytics.generationReadySentCount(memberId)).isEqualTo(1);
        RecordingPostHogAnalytics.GenerationReadySentEvent event = recordingAnalytics.lastGenerationReadySent(memberId);
        assertThat(event.mode()).isEqualTo("REGENERATE");
        assertThat(event.folderId()).isEqualTo(seed.folderId());
        assertThat(event.jobId()).isEqualTo(jobId);
    }

    @Test
    void 재생성_잡이_실패하면_푸시를_보내지_않는다() throws Exception {
        String token = memberWithFcmToken("sub-regen-push-fail-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        Seed seed = seedPremiumFor(token);
        stubLlmFailure();

        String jobId = regenerateAccepted(token, seed);

        job(token, jobId).andExpect(jsonPath("$.status").value("FAILED"));
        assertThat(recordingSender.sendCountTo(memberId)).isZero();
        assertThat(recordingAnalytics.generationReadySentCount(memberId)).isZero();
    }

    @Test
    void 수신거부한_회원에게는_재생성_완료_푸시를_보내지_않는다() throws Exception {
        String token = memberWithFcmToken("sub-regen-push-optout-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        Seed seed = seedPremiumFor(token);
        disableReminder(token);

        String jobId = regenerateAccepted(token, seed);

        job(token, jobId).andExpect(jsonPath("$.status").value("SUCCEEDED"));
        assertThat(recordingSender.sendCountTo(memberId)).isZero();
        assertThat(recordingAnalytics.generationReadySentCount(memberId)).isZero();
    }

    @Test
    void 재생성_뒤_상세나_잡을_다시_조회해도_푸시는_한_번뿐이다() throws Exception {
        String token = memberWithFcmToken("sub-regen-push-once-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        Seed seed = seedPremiumFor(token);

        String jobId = regenerateAccepted(token, seed);
        job(token, jobId).andExpect(status().isOk());
        detail(token, seed.reportId()).andExpect(status().isOk());
        regenerate(token, seed.reportId()).andExpect(status().isConflict());

        assertThat(recordingSender.sendCountTo(memberId)).isEqualTo(1);
    }

    @Test
    void 일반_생성_잡이_성공하면_GENERATE_문구의_folder_푸시를_한_번_보낸다() throws Exception {
        String token = memberWithFcmToken("sub-gen-push-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        String fileId = seedFile(memberId, "CS 노트");

        MvcResult result = mockMvc.perform(post("/api/reviews")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"folders\": [ {\"name\": \"CS 정리\", \"fileIds\": [\"" + fileId + "\"]} ]}"))
                .andExpect(status().isAccepted())
                .andReturn();
        String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
        String folderId = JsonPath.read(job(token, jobId)
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andReturn().getResponse().getContentAsString(), "$.folderId");

        assertThat(recordingSender.sendCountTo(memberId)).isEqualTo(1);
        ReminderMessage message = recordingSender.lastMessageTo(memberId);
        assertThat(message.title()).isEqualTo("📝 CS 정리 퀴즈 준비 완료!");
        assertThat(message.body()).isEqualTo("지금 바로 첫 문제를 풀어보세요");
        assertThat(message.deeplinkType()).isEqualTo("folder");
        assertThat(message.extras())
                .containsEntry("folderId", folderId)
                .containsEntry("jobId", jobId);
        assertThat(recordingAnalytics.lastGenerationReadySent(memberId).mode()).isEqualTo("GENERATE");
    }

    @Test
    void 일반_생성_잡이_실패하면_푸시를_보내지_않는다() throws Exception {
        String token = memberWithFcmToken("sub-gen-push-fail-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        String fileId = seedFile(memberId, "CS 노트");
        stubLlmFailure();

        MvcResult result = mockMvc.perform(post("/api/reviews")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"folders\": [ {\"fileIds\": [\"" + fileId + "\"]} ]}"))
                .andExpect(status().isAccepted())
                .andReturn();
        String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
        job(token, jobId).andExpect(jsonPath("$.status").value("FAILED"));

        assertThat(recordingSender.sendCountTo(memberId)).isZero();
    }

    // --- 시드 ---

    /** 이미 로그인(FCM 토큰 등록)한 회원에게 프리미엄 + 완료된 1회독(약점 A2)을 시드한다. */
    private Seed seedPremiumFor(String token) {
        giveSubscription(subjectOf(token), java.time.Instant.now().plus(java.time.Duration.ofDays(30)));
        Seed seed = seedCompletedCycle(token, "리포트폴더", COMPLETED_AT);
        alignSourceText(seed.folderId());
        return seed;
    }

    // ReviewApiIntegrationTest 와 같은 방식 — 토큰이 재어진 md 파일 하나(통째 생성 경로, FakeLlmClient.commands)
    private String seedFile(String memberId, String name) {
        byte[] bytes = "# 노트\n\n내용".getBytes(StandardCharsets.UTF_8);
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/notion/" + memberId + "/"
                + UUID.randomUUID() + ".md";
        s3ContentReader.register(url, bytes);
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, name, FileType.MD, bytes.length, url));
        contentRepository.updateLlmInputTokens(content.getId(), 1_000);
        return content.getId();
    }
}
