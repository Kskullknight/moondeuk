# Swagger(OpenAPI) 문서화 추가

## 무엇을

springdoc-openapi 기반 Swagger UI를 추가해 전체 REST API를 자동 문서화했다. 컨트롤러 5종(인증·복습 생성·연동·노션 OAuth·노션 항목) 전 엔드포인트와 요청/응답 DTO에 상세 애노테이션을 달았다.

- 문서 엔드포인트: `GET /v3/api-docs`(JSON), `GET /swagger-ui.html`(UI).
- 인증 스킴: HTTP Bearer(JWT)를 전역 기본으로 요구하고, `/api/auth/**`·`/api/connections/notion/callback`은 인증 없이 호출 가능함을 문서에 명시.
- **노출은 dev 프로파일 전용** — 운영 기본값은 springdoc 비활성.

## 어떻게

- 의존성: `build.gradle`에 `org.springdoc:springdoc-openapi-starter-webmvc-ui:3.0.3` 추가. Spring Boot 4 / Framework 7 호환은 springdoc **3.x**만 가능(2.x는 Boot 3 전용)하여 안정판 3.0.3으로 고정.
- 프로파일 제어:
  - `application.properties`에 `springdoc.api-docs.enabled=false`, `springdoc.swagger-ui.enabled=false`(운영 기본 비활성).
  - `application-dev.properties`(신규)에서 두 플래그를 `true`로 켜고 `springdoc.swagger-ui.path=/swagger-ui.html` 지정. `--spring.profiles.active=dev`로 기동할 때만 문서/UI가 생성된다.
- 보안: `SecurityConfig`에 `/swagger-ui/**`, `/swagger-ui.html`, `/v3/api-docs/**`, `/v3/api-docs.yaml` permitAll 화이트리스트 추가. springdoc 비활성 시 해당 경로는 매핑 자체가 없어 운영에서도 무해.
- OpenAPI 정의: `shared/config/OpenApiConfig`(신규) `@Bean OpenAPI` — Info(title `문득 API`, version `v1`), `bearerAuth` HTTP Bearer(JWT) SecurityScheme, 전역 SecurityRequirement.
- 애노테이션:
  - 컨트롤러: `@Tag`, 각 엔드포인트 `@Operation` + 실제 상태코드 반영한 `@ApiResponse`(202/204/302/400/403/404/409/502), 경로변수·쿼리 `@Parameter`.
  - 인증 불필요 엔드포인트: `AuthController`(클래스 레벨)와 `NotionOauthController.callback`에 `@SecurityRequirements`(빈)로 전역 요구 해제.
  - DTO: `member/review/connection`의 요청·응답 record 컴포넌트에 `@Schema(description[, example, nullable])`.
- 검증: `./gradlew build`(springdoc 3.0.3 해석·컴파일) + 전체 테스트 그린. 임시 통합 테스트(H2 전체 컨텍스트 + springdoc 활성)로 `/v3/api-docs`가 200으로 서빙되고 `문득 API` title·`bearerAuth`(bearer/JWT) 스킴·전역 `security`·`/api/auth/google`·callback의 `security:[]` 재정의·`@Tag`/`@ApiResponse(202)` 반영을 확인한 뒤 삭제.

## 왜

프론트엔드·클라이언트가 코드를 읽지 않고도 엔드포인트·스키마·인증 방식을 확인할 수 있는 실행 가능한 API 명세가 필요했다. 운영에서 명세를 외부에 노출하지 않도록 springdoc `enabled` 플래그로 dev 프로파일에서만 켜고, 보안 화이트리스트는 상시 두되 실제 노출은 플래그로만 제어해 운영 안전성을 확보했다. 기존 엔드포인트 시그니처·동작은 변경하지 않았다(애노테이션·설정만 추가).
