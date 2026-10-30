package kr.moondeuk.api.shared.auth;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.shared.logging.MdcMemberIdFilter;

import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(AuthProperties.class)
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           MemberRepository memberRepository,
                                           @Value("${app.terms.current-version}") String currentTermsVersion,
                                           @Value("${app.terms.enforce-current-version}") boolean enforceCurrentTermsVersion)
            throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        // ALB 헬스체크 경로 — 인증 없이 접근 가능해야 함
                        .requestMatchers("/actuator/health").permitAll()
                        // 메트릭은 같은 태스크의 ADOT 사이드카가 localhost로 읽는다.
                        // 공개 차단은 ALB 리스너 규칙(/actuator/* → 404)이 담당.
                        .requestMatchers("/actuator/prometheus").permitAll()
                        .requestMatchers("/api/auth/**").permitAll()
                        // 강제 업데이트 판정 — 앱은 로그인 전에 확인한다
                        .requestMatchers("/api/app/version-policy").permitAll()
                        // 개발자 콘솔 페이지(/workbench)·부트스트랩 설정(/api/dev/config). 페이지 파일은 JAR 에 없고(workbench/ui)
                        // 로컬 compose 가 마운트할 때만 존재한다 — 배포 환경에서는 정적 핸들러에 파일이 없어 404 (DEV-442).
                        // 실제 노출은 app.dev-api.enabled가 결정 — 꺼지면 핸들러/빈이 없어 404
                        .requestMatchers("/workbench/**", "/api/dev/config").permitAll()
                        // 노션 OAuth redirect는 브라우저가 토큰 없이 도착한다
                        .requestMatchers("/api/connections/notion/callback").permitAll()
                        // RevenueCat 웹훅 — 자체 Authorization 헤더 대조로 인증한다(컨트롤러에서 검증)
                        .requestMatchers("/api/webhooks/revenuecat").permitAll()
                        // Swagger UI/OpenAPI 문서 - 실제 노출은 springdoc enabled 플래그(dev 프로파일)로만 제어된다
                        .requestMatchers("/swagger-ui/**", "/swagger-ui.html", "/v3/api-docs/**", "/v3/api-docs.yaml").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults()))
                .addFilterAfter(new MdcMemberIdFilter(), AuthorizationFilter.class)
                .addFilterAfter(new MemberAccessFilter(memberRepository, currentTermsVersion,
                        enforceCurrentTermsVersion), MdcMemberIdFilter.class);
        return http.build();
    }

    @Bean
    public JwtEncoder jwtEncoder(AuthProperties properties) {
        RSAKey rsaKey = new RSAKey.Builder(parsePublicKey(properties.jwt().publicKey()))
                .privateKey(parsePrivateKey(properties.jwt().privateKey()))
                .keyID("moondeuk-auth-key")
                .build();
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(rsaKey)));
    }

    // 자체 액세스 토큰 검증용 - 구글 ID 토큰 디코더는 GoogleIdTokenVerifier 내부에만 존재한다
    @Bean
    public JwtDecoder jwtDecoder(AuthProperties properties) {
        return NimbusJwtDecoder.withPublicKey(parsePublicKey(properties.jwt().publicKey())).build();
    }

    private static RSAPublicKey parsePublicKey(String key) {
        try {
            return (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(decodePem(key)));
        } catch (Exception e) {
            throw new IllegalStateException("공개키(app.auth.jwt.public-key)를 읽을 수 없습니다.", e);
        }
    }

    private static RSAPrivateKey parsePrivateKey(String key) {
        try {
            return (RSAPrivateKey) KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(decodePem(key)));
        } catch (Exception e) {
            throw new IllegalStateException("개인키(app.auth.jwt.private-key)를 읽을 수 없습니다.", e);
        }
    }

    // PEM 헤더 유무와 무관하게 base64(DER)로 정규화한다
    private static byte[] decodePem(String key) {
        String base64 = key.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
        return Base64.getDecoder().decode(base64);
    }
}
