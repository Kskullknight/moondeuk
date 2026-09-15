package kr.moondeuk.api.shared.config;

import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 개발자 콘솔 페이지(/workbench) 서빙 검증 — 게이트(app.dev-api.enabled=true, test properties)가 켜진 상태에서
 * 리다이렉트·페이지·스크립트가 무인증으로 열리는지만 본다. HTML/JS 동작은 자동 테스트 없이 수동 체크리스트로 확인한다.
 */
class DevConsolePageIntegrationTest extends AbstractApiIntegrationTest {

    @Nested
    class 진입_경로 {

        @Test
        void workbench는_index로_리다이렉트된다() throws Exception {
            // when & then
            mockMvc.perform(get("/workbench"))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(header().string("Location", endsWith("/workbench/index.html")));
        }

        @Test
        void 슬래시로_끝나는_workbench도_index로_리다이렉트된다() throws Exception {
            // when & then
            mockMvc.perform(get("/workbench/"))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(header().string("Location", endsWith("/workbench/index.html")));
        }
    }

    @Nested
    class 정적_리소스 {

        @Test
        void 콘솔_페이지는_인증_없이_열리고_세_탭과_설정_경로를_담는다() throws Exception {
            // when — 정적 리소스 응답엔 charset이 없어 MockMvc 기본 디코딩(ISO-8859-1)이 한글을 깨뜨린다: 바이트를 UTF-8로 읽는다
            String html = mockMvc.perform(get("/workbench/index.html"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

            // then
            assertThat(html).contains("앱 흐름");
            assertThat(html).contains("워크벤치");
            assertThat(html).contains("/api/dev/config");
        }

        @Test
        void 공용_스크립트는_인증_없이_열린다() throws Exception {
            // when & then
            mockMvc.perform(get("/workbench/api.js"))
                    .andExpect(status().isOk());
        }

        @Test
        void 워크벤치_탭_스크립트는_인증_없이_열린다() throws Exception {
            // when & then
            mockMvc.perform(get("/workbench/workbench.js"))
                    .andExpect(status().isOk());
        }
    }
}
