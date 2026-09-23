package kr.moondeuk.api.billing.api;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.billing.application.GenerationBillingService;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.credit.application.CreditService.JobCharge;
import kr.moondeuk.api.credit.exception.InsufficientCreditException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.FakeS3ContentReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 생성 과금의 끝-끝 검증(DEV-518) — 구독 크레딧 먼저·부족분은 유효기간 없는 크레딧, 환불은 차감된 버킷으로.
// 테스트 컨텍스트는 비동기 실행기를 동기로 바꾸므로 POST /api/reviews 가 돌아오면 잡 정산까지 끝나 있다.
class GenerationBillingApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    @Autowired
    GenerationBillingService billingService;

    @Autowired
    @Qualifier("sdkBedrockLlmClient")
    LlmClient llmClient;

    @BeforeEach
    void reset() {
        FakeLlmClient fake = (FakeLlmClient) llmClient;
        fake.commands = List.of(new QuizCommand("DDD란?", "도메인 주도 설계",
                List.of("도메인 주도 설계", "데이터 주도 설계", "절차 지향 설계", "관점 지향 설계")));
        fake.failNext = false;
        fake.error = null;
    }

    @Test
    void 구독_3개와_팩_2개를_가진_회원의_5파일_요청은_두_버킷을_섞어_성공한다() throws Exception {
        String token = login("billing-mix-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        givenSubscriber(memberId, 3, 2);

        String jobId = requestGeneration(token, seedFiles(memberId, 5));

        assertThat(balances(memberId)).containsExactly(0, 0);
        assertThat(ledger(jobId, "GENERATION_SPEND")).containsExactlyInAnyOrder("SUBSCRIPTION:-3", "PURCHASED:-2");
        assertThat(ledger(jobId, "GENERATION_REFUND")).isEmpty();
    }

    @Test
    void 실패_파일분은_유효기간_없는_크레딧부터_환불되고_재정산에도_이중_환불되지_않는다() throws Exception {
        String token = login("billing-refund-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        givenSubscriber(memberId, 3, 2);
        ((FakeLlmClient) llmClient).failNext = true; // 첫 파일만 실패

        String jobId = requestGeneration(token, seedFiles(memberId, 5));

        assertThat(balances(memberId)).containsExactly(0, 1);
        assertThat(ledger(jobId, "GENERATION_REFUND")).containsExactly("PURCHASED:1");

        // 재기동 복구가 같은 잡을 전량 실패로 다시 정산해도 — PURCHASED 환불 키는 이미 쓰였고, 구독분만 새로 돌아간다
        billingService.settle(memberId, jobId, 5, 4);
        assertThat(balances(memberId)).containsExactly(0, 1);
    }

    @Test
    void 합계가_부족하면_403이고_한_건도_차감되지_않는다() throws Exception {
        String token = login("billing-short-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        givenSubscriber(memberId, 3, 1);

        mockMvc.perform(post("/api/reviews")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody(seedFiles(memberId, 5))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_CREDIT"))
                .andExpect(jsonPath("$.balance").value(4))
                .andExpect(jsonPath("$.requested").value(5));

        assertThat(balances(memberId)).containsExactly(3, 1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM credit_transaction WHERE member_id = ? AND type = 'GENERATION_SPEND'",
                Long.class, memberId)).isZero();
    }

    @Test
    void 구독이_끝났는데_남아_있는_구독_크레딧은_차감_시점에_소멸한다() throws Exception {
        String token = login("billing-stale-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        givenSubscriber(memberId, 3, 6);
        // 만료 웹훅이 누락된 상황 — 구독은 끝났지만 구독 크레딧이 남아 있다
        jdbcTemplate.update(
                "UPDATE member_subscription SET expires_at = DATE_SUB(NOW(), INTERVAL 1 DAY) WHERE member_id = ?",
                memberId);

        String jobId = requestGeneration(token, seedFiles(memberId, 1));

        assertThat(balances(memberId)).containsExactly(0, 5);
        assertThat(ledger(jobId, "GENERATION_SPEND")).containsExactly("PURCHASED:-1");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT amount FROM credit_transaction WHERE member_id = ? AND type = 'SUBSCRIPTION_EXPIRE'",
                Integer.class, memberId)).isEqualTo(-3);
    }

    @Test
    void 동시_요청은_합계_잔액을_넘겨_차감할_수_없다() throws Exception {
        String token = login("billing-race-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        givenSubscriber(memberId, 2, 2); // 합계 4 — 3파일 요청 둘 중 하나만 통과해야 한다

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            results.add(pool.submit(() -> {
                start.await();
                try {
                    billingService.charge(memberId, List.of(new JobCharge(UUID.randomUUID().toString(), 3)));
                    return true;
                } catch (InsufficientCreditException e) {
                    return false;
                }
            }));
        }
        start.countDown();
        long succeeded = 0;
        for (Future<Boolean> result : results) {
            succeeded += result.get() ? 1 : 0;
        }
        pool.shutdown();

        assertThat(succeeded).isEqualTo(1);
        assertThat(balances(memberId)).containsExactly(0, 1);
    }

    // 활성 구독 + 버킷별 잔액을 직접 심는다(가입 보너스 6은 덮어쓴다)
    private void givenSubscriber(String memberId, int subscription, int purchased) {
        jdbcTemplate.update("""
                INSERT INTO member_subscription (member_id, entitlement, store, environment, expires_at, updated_at)
                VALUES (?, 'premium', 'PLAY_STORE', 'SANDBOX', DATE_ADD(NOW(), INTERVAL 1 DAY), NOW())
                """, memberId);
        jdbcTemplate.update(
                "UPDATE member_credit SET subscription_balance = ?, balance = ? WHERE member_id = ?",
                subscription, purchased, memberId);
    }

    private String requestGeneration(String token, List<String> fileIds) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/reviews")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody(fileIds)))
                .andExpect(status().isAccepted())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
    }

    private static String requestBody(List<String> fileIds) {
        String ids = fileIds.stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(", "));
        return "{\"folders\": [ {\"name\": \"과금 검증\", \"fileIds\": [" + ids + "]} ]}";
    }

    private List<String> seedFiles(String memberId, int count) {
        return IntStream.range(0, count).mapToObj(i -> {
            byte[] bytes = "# 노트\n\n내용".getBytes(StandardCharsets.UTF_8);
            String url = "https://test-bucket.s3.us-east-1.amazonaws.com/notion/" + memberId + "/"
                    + UUID.randomUUID() + ".md";
            s3ContentReader.register(url, bytes);
            Content content = contentRepository.save(Content.create(
                    UUID.randomUUID().toString(), memberId, "노트 " + i, FileType.MD, bytes.length, url));
            return content.getId();
        }).toList();
    }

    // [subscription, purchased]
    private List<Integer> balances(String memberId) {
        return jdbcTemplate.queryForObject(
                "SELECT subscription_balance, balance FROM member_credit WHERE member_id = ?",
                (rs, rowNum) -> List.of(rs.getInt(1), rs.getInt(2)), memberId);
    }

    // "BUCKET:amount"
    private List<String> ledger(String jobId, String type) {
        return jdbcTemplate.queryForList(
                "SELECT CONCAT(bucket, ':', amount) FROM credit_transaction WHERE ref_id = ? AND type = ?",
                String.class, "job:" + jobId, type);
    }
}
