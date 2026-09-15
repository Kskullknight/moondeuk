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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * app.dev-api.enabled 게이트가 개발자용 컨트롤러 3종과 콘솔 리소스 설정을 함께 거르는지 검증한다.
 * 게이트 on 동작은 통합 테스트(test properties에서 true)가 덮으므로 여기서는 off·리다이렉트만 다룬다.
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
        void 게이트가_없으면_dev_컨트롤러와_콘솔_설정이_등록되지_않는다() {
            // given — 조건이 등록 단계에서 거르므로 컨트롤러 의존 빈은 필요 없다
            WebApplicationContextRunner withoutGate = runner.withUserConfiguration(
                    DevConsoleWebConfig.class,
                    GenerationPreviewController.class,
                    WorkbenchController.class,
                    DevConfigController.class);

            // when & then
            withoutGate.run(context -> {
                assertThat(context).doesNotHaveBean(DevConsoleWebConfig.class);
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
                            DevConsoleWebConfig.class,
                            GenerationPreviewController.class,
                            WorkbenchController.class,
                            DevConfigController.class)
                    .withPropertyValues("app.dev-api.enabled=false");

            // when & then — 핸들러가 없어 기본 정적 핸들러로 떨어지고 파일이 없어 404
            gateOff.run(context -> {
                assertThat(context).doesNotHaveBean(DevConsoleWebConfig.class);
                MockMvc mvc = mockMvc(context);
                mvc.perform(get("/workbench")).andExpect(status().isNotFound());
                mvc.perform(get("/workbench/index.html")).andExpect(status().isNotFound());
            });
        }
    }

    @Nested
    class 게이트가_켜진_경우 {

        @Test
        void 게이트가_true면_workbench가_index로_리다이렉트된다() {
            // given
            WebApplicationContextRunner gateOn = runner
                    .withUserConfiguration(DevConsoleWebConfig.class)
                    .withPropertyValues("app.dev-api.enabled=true");

            // when & then — 페이지 자체(/workbench/index.html 200)는 콘솔 페이지 PR에서 검증한다
            gateOn.run(context -> {
                assertThat(context).hasSingleBean(DevConsoleWebConfig.class);
                mockMvc(context).perform(get("/workbench"))
                        .andExpect(status().is3xxRedirection())
                        .andExpect(header().string("Location", "/workbench/index.html"));
            });
        }
    }
}
