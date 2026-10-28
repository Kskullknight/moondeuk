package kr.moondeuk.api.review.report;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 운영 차단 근거 — app.dev-api.enabled 가 켜져 있어도 premium-toggle 프로퍼티가 꺼지면 토글 빈이 없어 404.
 * @SpringBootTest 는 서브클래스 애노테이션이 부모를 완전히 대체하므로 allow-bean-definition-overriding 을 다시 켠다.
 */
@SpringBootTest(properties = {
        "spring.main.allow-bean-definition-overriding=true",
        "app.dev-api.premium-toggle.enabled=false"
})
class DevPremiumToggleDisabledApiTest extends ReportApiTestSupport {

    @Test
    void 토글_프로퍼티가_꺼져_있으면_404() throws Exception {
        Seed seed = seedCompletedCycle("prem-toggle-disabled");

        mockMvc.perform(put("/api/dev/workbench/regen/premium")
                        .header("Authorization", "Bearer " + seed.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isNotFound());

        // 같은 게이트(@DevApi)의 읽기 전용 조회는 살아 있다
        mockMvc.perform(get("/api/dev/workbench/regen/folders/" + seed.folderId())
                        .header("Authorization", "Bearer " + seed.token()))
                .andExpect(status().isOk());
    }
}
