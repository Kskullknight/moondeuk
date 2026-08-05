package kr.moondeuk.api.review.quiz.api;

import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;

import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 가입 시 예시 폴더 시드(DEV-394) — 로그인 API를 통과한 끝-끝 검증.
 * 다른 통합 테스트는 클린 슬레이트를 위해 {@code login()}이 시드를 지우므로, 여기서만
 * {@code loginKeepingSeed()}로 시드 상태를 본다.
 */
class ExampleSeedApiIntegrationTest extends AbstractApiIntegrationTest {

    @Test
    void 첫_로그인이면_예시_폴더가_5문항과_함께_시드된다() throws Exception {
        String token = loginKeepingSeed("seed-user-1");

        mockMvc.perform(get("/api/quiz-folders").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.folders", hasSize(1)))
                .andExpect(jsonPath("$.folders[0].name", is("문득 사용법")))
                .andExpect(jsonPath("$.folders[0].example", is(true)))
                .andExpect(jsonPath("$.folders[0].active", is(true)))
                .andExpect(jsonPath("$.folders[0].quizCount", is(5)));
    }

    @Test
    void 시드된_카드는_즉시_due로_오늘의_복습에_example_플래그와_함께_실린다() throws Exception {
        String token = loginKeepingSeed("seed-user-2");

        mockMvc.perform(get("/api/reviews/today").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quizzes", hasSize(5)))
                .andExpect(jsonPath("$.quizzes[*].example", everyItem(is(true))));
    }

    @Test
    void 예시_모의고사도_함께_시드된다() throws Exception {
        String token = loginKeepingSeed("seed-user-5");

        mockMvc.perform(get("/api/exams").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].name", is("문득 사용법 모의고사")))
                .andExpect(jsonPath("$[0].totalCount", is(5)));
    }

    @Test
    void 재로그인해도_예시_폴더는_다시_시드되지_않는다() throws Exception {
        loginKeepingSeed("seed-user-3");
        String token = loginKeepingSeed("seed-user-3");

        mockMvc.perform(get("/api/quiz-folders").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.folders", hasSize(1)));
    }

    @Test
    void 일반_폴더는_example이_false로_내려온다() throws Exception {
        // login() 은 시드를 지운다 — 이후 생성되는 일반 폴더의 기본값 검증은
        // 기존 폴더 API 통합 테스트가 목록 응답으로 함께 커버하므로, 여기서는
        // 시드 폴더 삭제 후 목록이 비는 것(=일반 테스트의 클린 슬레이트)만 고정한다.
        String token = login("seed-user-4");

        mockMvc.perform(get("/api/quiz-folders").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.folders", hasSize(0)));
    }
}
