package kr.moondeuk.api.review.workbench.api;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

// 정적 리소스 핸들러는 하위 디렉터리의 index.html을 자동으로 열지 않는다 — /workbench, /workbench/ 를 페이지로 보낸다
@Configuration
public class WorkbenchViewConfig implements WebMvcConfigurer {

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addRedirectViewController("/workbench", "/workbench/index.html");
        registry.addRedirectViewController("/workbench/", "/workbench/index.html");
    }
}
