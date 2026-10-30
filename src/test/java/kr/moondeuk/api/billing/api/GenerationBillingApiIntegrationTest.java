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

// 생성 과금의 끝-끝 검증(DEV-518 → 2026-10 토큰 비례 개편) — 무료는 토큰 비례 크레딧 선차감(구독 버킷 잔여분 먼저),
// 프리미엄은 무차감(무제한). 환불은 차감된 버킷으로.
// 테스트 컨텍스트는 비동기 실행기를 동기로 바꾸므로 POST /api/reviews 가 돌아오면 잡 정산까지 끝나 있다.
// 시드 파일은 수십 토큰짜리라 파일당 ⌈토큰÷1만⌉ = 최소 1크레딧 — 종전 파일당 1크레딧과 같은 수치로 검증한다.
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
    void 구독_버킷_3과_영구_2를_가진_무료_회원의_5파일_요청은_두_버킷을_섞어_성공한다() throws Exception {
        String token = login("billing-mix-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        givenBalances(memberId, 3, 2);

        String jobId = requestGeneration(token, seedFiles(memberId, 5));

        assertThat(balances(memberId)).containsExactly(0, 0);
        assertThat(ledger(jobId, "GENERATION_SPEND")).containsExactlyInAnyOrder("SUBSCRIPTION:-3", "PURCHASED:-2");
        assertThat(ledger(jobId, "GENERATION_REFUND")).isEmpty();
    }

    @Test
    void 실패_파일분_크레딧은_유효기간_없는_크레딧부터_환불되고_재정산에도_이중_환불되지_않는다() throws Exception {
        String token = login("billing-refund-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        givenBalances(memberId, 3, 2);
        ((FakeLlmClient) llmClient).failNext = true; // 첫 파일만 실패

        String jobId = requestGeneration(token, seedFiles(memberId, 5));

        assertThat(balances(memberId)).containsExactly(0, 1);
        assertThat(ledger(jobId, "GENERATION_REFUND")).containsExactly("PURCHASED:1");

        // 같은 실패분(1크레딧)이 다시 정산돼도 — (GENERATION_REFUND, job, PURCHASED) 멱등 키라 이중 환불이 없다
        billingService.settle(memberId, jobId, 1);
        assertThat(balances(memberId)).containsExactly(0, 1);
    }

    // 2026-10 개편 — 프리미엄(구독 활성)은 무차감 무제한. 선차감이 없으니 정산 환불도 자연히 없다.
    @Test
    void 프리미엄_회원의_요청은_크레딧을_전혀_차감하지_않는다() throws Exception {
        String token = login("billing-premium-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        givenPremium(memberId);

        String jobId = requestGeneration(token, seedFiles(memberId, 2));

        // 가입 보너스 30 그대로 — SPEND·REFUND 원장도 비어 있다
        assertThat(balances(memberId)).containsExactly(0, 30);
        assertThat(ledger(jobId, "GENERATION_SPEND")).isEmpty();
        assertThat(ledger(jobId, "GENERATION_REFUND")).isEmpty();
    }

    @Test
    void 합계가_부족하면_403이고_한_건도_차감되지_않는다() throws Exception {
        String token = login("billing-short-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        givenBalances(memberId, 3, 1);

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

    // 구독 종료 시 구독 크레딧을 소멸시키던 차감 시점 안전망은 2026-10 개편으로 삭제됐다 —
    // 남은 구독 버킷 잔액은 V15 가 영구로 이관했고, 이후 잔여분이 있어도 소멸 없이 그대로 차감에 쓰인다.
    @Test
    void 구독이_끝난_회원의_구독_버킷_잔여분은_소멸_없이_차감에_쓰인다() throws Exception {
        String token = login("billing-stale-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        givenPremium(memberId);
        givenBalances(memberId, 3, 6);
        // 구독 만료 — 프리미엄 무차감 대상에서 벗어나 일반 차감 경로를 탄다
        jdbcTemplate.update(
                "UPDATE member_subscription SET expires_at = DATE_SUB(NOW(), INTERVAL 1 DAY) WHERE member_id = ?",
                memberId);

        String jobId = requestGeneration(token, seedFiles(memberId, 1));

        assertThat(balances(memberId)).containsExactly(2, 6);
        assertThat(ledger(jobId, "GENERATION_SPEND")).containsExactly("SUBSCRIPTION:-1");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM credit_transaction WHERE member_id = ? AND type = 'SUBSCRIPTION_EXPIRE'",
                Long.class, memberId)).isZero();
    }

    @Test
    void 동시_요청은_합계_잔액을_넘겨_차감할_수_없다() throws Exception {
        String token = login("billing-race-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        givenBalances(memberId, 2, 2); // 합계 4 — 3크레딧 요청 둘 중 하나만 통과해야 한다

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

    // 버킷별 잔액을 직접 심는다(가입 보너스 30은 덮어쓴다) — 구독 행은 만들지 않아 무료 회원 차감 경로를 탄다
    private void givenBalances(String memberId, int subscription, int purchased) {
        jdbcTemplate.update(
                "UPDATE member_credit SET subscription_balance = ?, balance = ? WHERE member_id = ?",
                subscription, purchased, memberId);
    }

    // 활성 구독 — 프리미엄 무차감(무제한) 경로
    private void givenPremium(String memberId) {
        jdbcTemplate.update("""
                INSERT INTO member_subscription (member_id, entitlement, store, environment, expires_at, updated_at)
                VALUES (?, 'premium', 'PLAY_STORE', 'SANDBOX', DATE_ADD(NOW(), INTERVAL 1 DAY), NOW())
                """, memberId);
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
            contentRepository.updateLlmInputTokens(content.getId(), 1_000); // 업로드 때 저장되는 토큰(DEV-645)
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
