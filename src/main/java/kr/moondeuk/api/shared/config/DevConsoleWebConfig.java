package kr.moondeuk.api.shared.config;

import org.jspecify.annotations.NonNull;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

// 개발자 콘솔 페이지(/workbench) 서빙. 페이지는 static/ 밖(classpath:/devconsole/)에 둔다 —
// 기본 정적 핸들러(/** → static/)는 무조건 서빙하므로 static/ 안에 두면 게이트로 막을 수 없다.
// 게이트가 꺼지면 이 빈이 없어 /workbench/**는 기본 핸들러로 떨어지고 파일이 없으니 404가 된다.
// 경로가 /dev 가 아닌 /workbench 인 이유: dev ALB 가 허용 목록(/api/*, /workbench*, swagger, health) 밖 경로를 404 로 끝낸다.
@Configuration
@DevApi
public class DevConsoleWebConfig implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(@NonNull ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/workbench/**")
                .addResourceLocations("classpath:/devconsole/")
                .setCacheControl(CacheControl.noCache());
    }

    @Override
    public void addViewControllers(@NonNull ViewControllerRegistry registry) {
        registry.addRedirectViewController("/workbench", "/workbench/index.html");
        registry.addRedirectViewController("/workbench/", "/workbench/index.html");
    }
}
