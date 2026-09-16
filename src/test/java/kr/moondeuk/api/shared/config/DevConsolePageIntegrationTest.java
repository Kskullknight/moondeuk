package kr.moondeuk.api.shared.config;

import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 개발자 콘솔 페이지는 서버가 서빙하지 않는다 — 파일은 JAR 밖(workbench/ui)에 있고 로컬 docker compose 마운트로만 연다.
 * 게이트(app.dev-api.enabled=true, test properties)가 켜져 있어도 클래스패스에 파일이 없어 404 다.
 */
class DevConsolePageIntegrationTest extends AbstractApiIntegrationTest {

    @Test
    void 콘솔_페이지와_스크립트는_서버가_서빙하지_않는다() throws Exception {
        // when & then
        mockMvc.perform(get("/workbench")).andExpect(status().isNotFound());
        mockMvc.perform(get("/workbench/")).andExpect(status().isNotFound());
        mockMvc.perform(get("/workbench/index.html")).andExpect(status().isNotFound());
        mockMvc.perform(get("/workbench/api.js")).andExpect(status().isNotFound());
        mockMvc.perform(get("/workbench/workbench.js")).andExpect(status().isNotFound());
    }
}
