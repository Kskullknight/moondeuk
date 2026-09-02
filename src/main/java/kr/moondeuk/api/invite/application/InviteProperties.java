package kr.moondeuk.api.invite.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

// 공유 링크는 랜딩 홈 고정 — moondeuk.kr 에 /invite/{code} 페이지가 없어 코드 경로는 404 였다(QA 2026-09-02).
// 코드는 앱이 공유 문구에 따로 싣고, 수신자는 앱에서 코드를 직접 입력해 귀속한다.
@ConfigurationProperties(prefix = "app.invite")
public record InviteProperties(String landingUrl) {

    public String shareUrl() {
        return landingUrl;
    }
}
