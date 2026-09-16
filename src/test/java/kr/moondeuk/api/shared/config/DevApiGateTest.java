package kr.moondeuk.api.shared.config;

import kr.moondeuk.api.review.generation.api.GenerationPreviewController;
import kr.moondeuk.api.review.workbench.api.DevConfigController;
import kr.moondeuk.api.review.workbench.api.WorkbenchController;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * app.dev-api.enabled 게이트가 개발자용 컨트롤러 3종을 거르는지 검증한다.
 * 게이트 on 동작은 통합 테스트(test properties에서 true)가 덮으므로 여기서는 off만 다룬다.
 * 콘솔 페이지는 서버가 서빙하지 않는다(workbench/ui, 로컬 compose 마운트 전용) — 게이트와 무관하게 /workbench 는 항상 404.
 * 새 SpringBootTest 컨텍스트를 만들지 않도록 WebApplicationContextRunner를 쓴다.
 */
class DevApiGateTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    WebMvcAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class));

    private static MockMvc mockMvc(WebApplicationContext context) {
        return MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Nested
    class 게이트가_꺼진_경우 {

        @Test
        void 게이트가_없으면_dev_컨트롤러가_등록되지_않는다() {
            // given — 조건이 등록 단계에서 거르므로 컨트롤러 의존 빈은 필요 없다
            WebApplicationContextRunner withoutGate = runner.withUserConfiguration(
                    GenerationPreviewController.class,
                    WorkbenchController.class,
                    DevConfigController.class);

            // when & then
            withoutGate.run(context -> {
                assertThat(context).doesNotHaveBean(GenerationPreviewController.class);
                assertThat(context).doesNotHaveBean(WorkbenchController.class);
                assertThat(context).doesNotHaveBean(DevConfigController.class);
            });
        }

        @Test
        void 게이트가_false면_dev_경로가_404다() {
            // given
            WebApplicationContextRunner gateOff = runner
                    .withUserConfiguration(
                            GenerationPreviewController.class,
                            WorkbenchController.class,
                            DevConfigController.class)
                    .withPropertyValues("app.dev-api.enabled=false");

            // when & then — 핸들러가 없어 기본 정적 핸들러로 떨어지고 파일이 없어 404
            gateOff.run(context -> {
                MockMvc mvc = mockMvc(context);
                mvc.perform(get("/workbench")).andExpect(status().isNotFound());
                mvc.perform(get("/workbench/index.html")).andExpect(status().isNotFound());
            });
        }
    }
}
