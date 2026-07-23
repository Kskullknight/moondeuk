package kr.moondeuk.api.exam.controller;

import kr.moondeuk.api.shared.auth.TokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 보안 필터(oauth2ResourceServer) → JwtCurrentMemberProvider 실배선 검증.
// X-Member-Id 임시 헤더 없이 Bearer 토큰만으로 exam API가 동작해야 한다.
@SpringBootTest
@AutoConfigureMockMvc
class ExamAuthIntegrationTest extends AbstractIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired TokenService tokenService;

    @Test
    void Bearer_토큰만으로_모의고사_목록을_조회한다() throws Exception {
        String accessToken = tokenService.issueAccessToken("member-exam-auth");

        mockMvc.perform(get("/api/exams")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));
    }

    @Test
    void 토큰_없으면_401() throws Exception {
        mockMvc.perform(get("/api/exams"))
                .andExpect(status().isUnauthorized());
    }
}
