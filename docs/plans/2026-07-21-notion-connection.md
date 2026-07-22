# 노션 워크스페이스 연동 구현 계획

> **실행 가이드 (새 세션용)**
> 이 문서는 사용자와의 그릴링 세션에서 확정·승인된 계획이다. 설계 결정을 재논의하지 말고 그대로 실행할 것.
>
> 1. 시작 전 읽을 것: 루트 `CONTEXT.md`(도메인 용어 — NotionConnection/NotionPage/SyncStatus/ConnectionStatus 정의됨), `member/domain/Member.java`(엔티티 템플릿), `member/infrastructure/persistence/`(리포지토리 4파일 패턴), `src/test/java/.../member/`(테스트 스타일), `docs/changes/2026-07-21-google-oauth-login.md`(변경 기록 문서 형식)
> 2. 브랜치: `git checkout -b feature/connection` (develop에서 분기). 완료 후 develop에 `--no-ff` 머지
> 3. 마일스톤 M1→M8 순서대로, 각 마일스톤 종료 시 해당 테스트 green 확인 후 다음으로. TDD 선호(테스트 먼저), Mockito 금지 — 인메모리 페이크
> 4. 테스트 스타일: 한국어 `@Nested`·메서드명, `// given // when // then` 주석(예외 검증은 `// when & then`), AssertJ
> 5. 구현 완료 후 `docs/changes/2026-07-21-notion-connection.md` 작성 필수(무엇을/어떻게/왜/배포 체크리스트)
> 6. Boot 4 주의: MockMvc import는 `org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc`, RestClient `defaultHeader`는 교체 방식, 테스트 H2는 `${random.uuid}` DB명 사용 중

## Context

사용자가 노션 워크스페이스를 연동하고, 캐시된 페이지 트리에서 페이지를 골라 퀴즈를 생성하는 기능. 그릴링 세션에서 설계 확정 완료(CONTEXT.md에 NotionConnection·NotionPage·SyncStatus·ConnectionStatus 용어 등록됨). 현재 connection 도메인은 빈 뼈대이고, ReviewService·리포지토리 전부 스텁이며, RestClient/비동기 인프라가 코드베이스에 아예 없다 — 이 계획이 셋 다 처음 도입한다.

**확정된 설계 (재논의 금지):**
- NotionConnection 전용 애그리거트 (범용 Connection 뼈대 삭제), UNIQUE(member_id, workspace_id), 재연동=upsert, access_token 평문
- 백엔드 콜백 OAuth (state는 일회용 DB 행 — 기존 JwtEncoder로 서명하면 액세스 토큰으로 오용 가능해서 제외)
- 페이지 수집: 연동 직후 자동 + POST /sync(202, SYNCING 중 409), 깊이 무관 전부 저장, 재동기화는 트랜잭션 전체 교체
- notion_page.parent_id는 **노션 page id 문자열** (row UUID 아님 — 전체 교체 시 안정성)
- 목록 응답은 2계층만(캐시), 검색은 **노션 /v1/search 실시간 프록시**(캐시 검색 아님 — 계획 단계에서 사용자 변경)
- 노션 401 → ConnectionStatus.REVOKED (SyncStatus.FAILED와 별개 개념)
- 퀴즈 생성: **quiz_generation_job 비동기** (202 + jobId, 폴링), 페이지 자기 블록만 추출(child_page 미하강) → 마크다운 → S3 → 기존 LlmClient
- 범위 외: 연동 해제 API, 토큰 암호화, ADR
- 브랜치: `feature/connection` → develop `--no-ff` 머지

## API 엔드포인트 명세

컨트롤러의 회원 식별: `@AuthenticationPrincipal Jwt jwt` → `jwt.getSubject()` (이 기능이 최초 패턴 수립). 에러 응답은 전부 `GlobalExceptionHandler`의 RFC-7807 ProblemDetail 형식(`{type, title, status, detail}`).

### 1. GET /api/connections — 연동 워크스페이스 목록
- 인증: Bearer / 요청: 없음
- 200:
```json
[
  {
    "connectionId": "c3f1…(UUID)",
    "workspaceId": "ws_abc",
    "workspaceName": "준수의 워크스페이스",
    "status": "ACTIVE",            // ACTIVE | REVOKED
    "syncStatus": "SYNCED",        // NEVER_SYNCED | SYNCING | SYNCED | FAILED
    "lastSyncedAt": "2026-07-21T14:00:00Z"   // null 가능
  }
]
```
- 연동 없으면 `[]`. 401: 토큰 없음/무효.

### 2. GET /api/connections/notion/authorize-url — 노션 인가 URL 발급
- 인증: Bearer / 요청: 없음
- 200:
```json
{ "authorizeUrl": "https://api.notion.com/v1/oauth/authorize?client_id=…&response_type=code&owner=user&redirect_uri=…&state=<UUID>" }
```
- 부수효과: notion_oauth_state 행 저장(TTL 10분), 만료 state 기회적 정리. 401.

### 3. GET /api/connections/notion/callback — 노션 redirect 수신 (permitAll, 브라우저 상대)
- 요청(쿼리): 성공 시 `?code=<코드>&state=<UUID>`, 사용자 거부 시 `?error=access_denied&state=…`
- 응답: 항상 **302** (JSON 없음, 예외를 절대 body로 내보내지 않음)
  - 성공: `Location: moondeuk://connections/notion?status=success&connectionId=<UUID>`
  - 실패: `Location: moondeuk://connections/notion?status=error&reason=<invalid_state|notion_error|denied>`
- 부수효과: state consume(일회용) → code 교환 → 커넥션 upsert(신규 connect 또는 reconnect: 토큰 교체+ACTIVE) → 트랜잭션 커밋 후 비동기 페이지 수집 시작.

### 4. POST /api/connections/{connectionId}/sync — 수동 재동기화
- 인증: Bearer / 요청 body: 없음
- **202** Accepted: body 없음 (수집은 비동기 — 결과는 5번 API의 syncStatus로 확인)
- 404 ConnectionNotFound / 403 타인 커넥션 / 409 이미 SYNCING(`ConnectionSyncInProgress`) / 409 REVOKED(`ConnectionRevoked` — 재연동 필요) / 401

### 5. GET /api/connections/{connectionId}/pages — 페이지 목록 (캐시, 2계층)
- 인증: Bearer / 요청: 없음 (검색 파라미터 없음 — 검색은 5-1로 분리)
- 200 — **2계층만**: parentId==null 루트 + 그 직계 자식:
```json
{
  "syncStatus": "SYNCED",
  "lastSyncedAt": "2026-07-21T14:00:00Z",
  "pages": [
    { "id": "notion-page-id-1", "parentId": null,                "objectType": "PAGE",     "title": "공부 노트" },
    { "id": "notion-db-id-2",   "parentId": "notion-page-id-1", "objectType": "DATABASE", "title": "정리 표" }
  ]
}
```
- `id`·`parentId`는 **노션 원본 id 문자열** (row UUID 아님 — 앱은 이 id를 그대로 6번 API의 notionPageIds에 보냄). 퀴즈 소스 선택 가능한 것은 `objectType=="PAGE"`만(앱 UI 규칙).
- SYNCING 중에도 현재 캐시 그대로 반환(앱이 syncStatus 보고 로딩 표시). REVOKED여도 캐시 조회 허용. NEVER_SYNCED면 `pages: []`.
- 404 / 403 / 401

### 5-1. GET /api/connections/{connectionId}/pages/search?query=키워드 — 노션 실시간 검색 (프록시)
- 인증: Bearer / 쿼리 파라미터: `query`(필수, 빈 문자열이면 400)
- 캐시를 조회하지 않고 커넥션 토큰으로 노션 `POST /v1/search`를 실시간 호출(query 전달, page_size 100 첫 페이지만 — 검색 UI엔 충분, 페이지네이션 없음)
- 200 (평탄 목록, parent 매핑은 수집과 동일 규칙):
```json
{
  "pages": [
    { "id": "notion-page-id-9", "parentId": "notion-page-id-1", "objectType": "PAGE", "title": "3주차 정리" }
  ]
}
```
- 실시간 호출이므로 ACTIVE 필수: 409 REVOKED / 노션 401 감지 시 커넥션 REVOKED 전환 후 409 / 노션 오류 502 / 404 / 403 / 401
- 검색 결과의 페이지가 캐시에 없을 수 있음(갓 공유된 페이지) — 6번 API의 "캐시 존재 검증"과 충돌 가능. 완화: 검색 결과로 선택된 페이지가 캐시에 없으면 6번 검증 시 404가 나므로, 앱은 검색 후 재동기화를 권하거나, 구현 시 6번 검증을 "캐시에 없으면 통과시키되 제목은 노션에서 조회"로 완화할지 결정(기본: 404 유지, 단순함 우선)

### 6. POST /api/reviews/notion — 노션 페이지(복수)로 퀴즈 생성 시작
- 인증: Bearer / 요청:
```json
{
  "connectionId": "c3f1…",
  "notionPageIds": ["notion-page-id-1", "notion-page-id-2"]
}
```
  (query 없음 — LlmClient 인터페이스는 유지하고 빈 문자열을 넘긴다; 프롬프트 템플릿의 `{query}`는 빈 값 렌더링)
- **202** — **페이지당 잡 1개** 생성(ERD의 quiz_generation_job이 source_reference·folder_id를 단수로 가지므로), 각 잡은 독립적으로 비동기 실행되어 각자 QuizFolder를 만든다:
```json
{
  "jobs": [
    { "notionPageId": "notion-page-id-1", "jobId": "j8a2…(UUID)", "status": "PENDING" },
    { "notionPageId": "notion-page-id-2", "jobId": "j9b3…(UUID)", "status": "PENDING" }
  ]
}
```
- 동기 검증(원자적 — 하나라도 실패하면 잡을 전혀 만들지 않음): 404 ConnectionNotFound → 403 타인 → 409 REVOKED → notionPageIds 빈 리스트면 400 → 캐시에 없는 페이지가 하나라도 있으면 404 NotionPageNotFound. 통과 시 N개 job(PENDING) 저장 후 N건 비동기 발사(동시 실행 수는 executor 풀이 자연 제어).
- 한 페이지의 실패(예: NoValidQuiz)는 그 잡만 FAILED — 다른 페이지 잡에 영향 없음.
- 401 / 502 NotionApi(검증 단계에서는 노션 호출 없음 — 502는 잡 내부에서만 발생하고 job.fail로 기록됨)

### 7. GET /api/reviews/jobs/{jobId} — 생성 잡 폴링
- 인증: Bearer / 요청: 없음
- 200:
```json
{
  "status": "RUNNING",       // PENDING | RUNNING | SUCCEEDED | FAILED
  "progress": 50,            // 0→30(추출)→50(S3)→80(LLM)→100
  "folderId": null,          // SUCCEEDED일 때만 non-null
  "errorMessage": null       // FAILED일 때만 non-null (예: "노션 연결이 해제되었습니다.")
}
```
- 404 JobNotFound / 403 타인 잡 / 401

### 에러 매핑 요약 (GlobalExceptionHandler 추가분)
| 예외 | HTTP |
|---|---|
| ConnectionNotFound, NotionPageNotFound, QuizGenerationJobNotFound | 404 |
| ConnectionAccessDenied | 403 |
| ConnectionSyncInProgress, ConnectionRevoked | 409 |
| NotionApi | 502 |
| InvalidOauthState | (콜백 내부 catch → redirect, 핸들러 미등록) |

## 컨벤션 준수 (탐색으로 확인됨)

- 엔티티: `member/domain/Member.java` 템플릿 — `@Entity` `@Getter` `@NoArgsConstructor(PROTECTED)`, String UUID id를 정적 팩토리에서 부여, snake_case `@Column`, `@Enumerated(STRING)`, 수동 `Instant createdAt` (BaseEntity/auditing 없음)
- 리포지토리 4파일 패턴: domain port → Spring Data `XxxJpaRepository` + 어댑터 `JpaXxxRepository` (`infrastructure/persistence/`)
- 예외: 도메인별 `exception/` 1클래스 1파일, 한국어 메시지, `shared/exception/GlobalExceptionHandler`에 ProblemDetail 매핑 추가
- 설정: `app.*` prefix `@ConfigurationProperties` record, 시크릿은 `${UPPER_SNAKE}` env
- 테스트: Mockito 금지 — 인메모리 페이크(static nested class), 한국어 `@Nested`·메서드명, `// given // when // then`, AssertJ. 통합은 `@SpringBootTest`+`@AutoConfigureMockMvc`(Boot 4 import: `org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc`), 영속성은 `@DataJpaTest`+`@Import(어댑터)`
- ddl-auto 없음 — DDL은 docs/changes 배포 체크리스트에 수기 기록

## 마일스톤

### M1. connection 도메인 (기존 뼈대 삭제)
`connection/domain/Connection.java`·`ConnectionType.java` 삭제. 신규:
- `SyncStatus`(NEVER_SYNCED/SYNCING/SYNCED/FAILED), `ConnectionStatus`(ACTIVE/REVOKED), `NotionObjectType`(PAGE/DATABASE)
- `NotionConnection` 엔티티: connect(정적 팩토리)/reconnect(토큰 교체+ACTIVE)/completeSync/failSync/revoke/isOwnedBy/isActive/isSyncing
- `NotionPage` 엔티티: id(UUID), connectionId, notionPageId, parentId(노션 id 문자열, nullable=루트), objectType, title, createdAt
- `NotionOauthState` 엔티티: state(UUID PK), memberId, expiresAt — issue()/isExpired()
- 예외 7종: ConnectionNotFound/ConnectionAccessDenied/ConnectionSyncInProgress/ConnectionRevoked/InvalidOauthState/NotionApi/NotionUnauthorized (+ 이후 NotionPageNotFound)
- 테스트: `NotionConnectionTest`(상태 전이), `NotionOauthStateTest`

### M2. connection 영속성 (4파일 × 3)
포트 핵심 시그니처:
- `NotionConnectionRepository`: save/findById/findByMemberIdAndWorkspaceId/findAllByMemberId/**markSyncing(조건부 UPDATE, 반환 행 수로 409 레이스 방지)**/markAllSyncingAsFailed
- `NotionPageRepository`: **replaceAllForConnection(한 트랜잭션 delete+insert)**/findAllByConnectionId/findByConnectionIdAndNotionPageId (제목 검색 메서드 없음 — 검색은 노션 프록시)
- `NotionOauthStateRepository`: save/**consume(조회+삭제 일회용)**/deleteAllExpired
- 테스트: `@DataJpaTest` — 복합 UK, markSyncing 중복 시 0, 전체 교체, consume 일회성

### M3. 노션 API 클라이언트 (코드베이스 최초 RestClient)
- `connection/infrastructure/notion/NotionProperties` (`app.connection.notion.*`: client-id/client-secret/redirect-uri/api-version=2025-09-03/base-url/app-callback-url=moondeuk://connections/notion/state-ttl=PT10M)
- `NotionConfig`: RestClient 빈 — baseUrl + `Notion-Version` defaultHeader 1회만 (주의: 메모리 — defaultHeader는 **교체** 방식)
- `NotionApiClient` 포트: `exchangeCode(code)` / `searchAllPages(token)`(전체 수집용 — page_size 100 커서 페이지네이션 내부 처리) / `searchPagesByQuery(token, query)`(검색 프록시용 — query 전달, 첫 페이지만) / `fetchPageMarkdown(token, pageId)`(재귀, child_page·child_database 미하강)
- `RestClientNotionApiClient`: token 교환은 Basic auth, 401 → NotionUnauthorizedException, 기타 → NotionApiException. **search 파싱은 2025-09-03 규칙** (이 버전은 database가 container/data_source로 분리됨 — ctx7로 확인):
  - `object=="page"` → PAGE 노드. parent 매핑: `page_id` → 그 id / `data_source_id` → 같은 parent 객체에 필수로 함께 오는 `database_id`를 parentId로 사용 / `workspace`·`block_id`·기타 → null(루트)
  - `object=="data_source"` → DATABASE 노드. **id는 소속 database_id로 저장**(멀티 소스 database는 하나의 노드로 dedupe, title은 data_source title). 이 노드의 parentId는 `GET /v1/databases/{database_id}`로 container의 parent(page_id/workspace) 조회 — sync 1회당 고유 database별 1콜, 런 내 캐시
  - 이렇게 하면 notion_page 트리 모양(PAGE/DATABASE, 페이지→표→행 페이지)과 6번 API는 구버전과 동일하게 유지됨. blocks API(`/v1/blocks/{id}/children`)는 이 버전에서도 동일 — child_page·child_database 미하강 규칙 그대로
- `NotionBlockMarkdownConverter`: 순수 클래스 — paragraph/heading/list/to_do/quote/code/divider/toggle/callout, 미지원 타입은 rich_text plain_text 폴백
- 테스트: 로컬 `HttpServer` 가짜 노션(AuthApiIntegrationTest의 JWKS 서버 기법 재사용), 컨버터는 순수 단위

### M4. OAuth 플로우
- `NotionOauthService`: buildAuthorizeUrl(state 발급, 만료분 기회적 정리) / handleCallback(`@Transactional` — state consume → code 교환 → upsert) → 커밋 후 컨트롤러가 syncAsync 트리거
- `NotionOauthController`: GET /authorize-url, GET /callback(예외를 GlobalExceptionHandler로 흘리지 말 것 — 브라우저 상대이므로 catch 후 `?status=error&reason=` redirect)
- `SecurityConfig.java:38` permitAll에 `/api/connections/notion/callback` 추가
- application.properties + test properties에 노션 설정 추가 (`NOTION_CLIENT_ID`/`NOTION_CLIENT_SECRET`/`NOTION_REDIRECT_URI`)

### M5. 비동기 인프라 + 페이지 수집
- `shared/config/AsyncConfig`: `@EnableAsync`만 (Boot 자동 구성 executor 사용, 커스텀 없음)
- `NotionPageSyncService`(별도 빈 — self-invocation 금지): startManualSync(소유권→ACTIVE→markSyncing==0이면 409) / `@Async` syncAsync(searchAllPages → replaceAllForConnection → completeSync; NotionUnauthorized → revoke+failSync; 기타 → failSync — 예외를 절대 조용히 삼키지 말고 로그). syncAsync 자체는 `@Transactional` 아님(내부 HTTP 장시간)
- `SyncRecoveryRunner`: `@EventListener(ApplicationReadyEvent)` — SYNCING 잔류→FAILED + 미완료 job→FAILED
- 테스트: 페이크 기반 — 성공/401→REVOKED/일반 실패/중복 409/타인 403

### M6. 목록·검색 API
- `NotionConnectionService`: listConnections / getPages(캐시 — parentId==null 루트 + 그 직계 자식만 인메모리 그룹핑) / searchPages(노션 프록시 — 소유권·ACTIVE 검증 후 `searchPagesByQuery` 호출, NotionUnauthorized 감지 시 revoke 저장 후 ConnectionRevokedException 재던짐). 캐시 조회(getPages)는 REVOKED여도 허용, 검색·sync·생성은 ACTIVE 요구
- `ConnectionController`(GET "", POST "/{id}/sync", GET "/{id}/pages", GET "/{id}/pages/search") + api/dto records
- `GlobalExceptionHandler` 매핑 추가: 404(ConnectionNotFound/NotionPageNotFound/JobNotFound), 403(AccessDenied), 409(SyncInProgress/Revoked), 502(NotionApi), 400(빈 query·빈 notionPageIds — `IllegalArgumentException` 또는 전용 예외)
- 테스트: `NotionConnectionServiceTest` — 2계층 필터링(손자 제외), 소유권, 검색 프록시(REVOKED 409·노션 401 시 revoke 전환)

### M7. review 측: JPA화 + 잡 + S3 업로드 + 비동기 생성
- **a.** `QuizFolder`·`Quiz` JPA화 (도메인 로직 불변, 기존 도메인 테스트 green이 회귀 게이트): QuizFolder에 `@OneToMany(cascade=ALL, orphanRemoval=true) @JoinColumn(name="folder_id")`, Quiz.folderId는 `insertable=false, updatable=false`. QuizFolder의 `@Setter` active는 JPA화 시 유지하되 컨벤션(intent 메서드) 위반이므로 가능하면 제거
- **b.** `QuizGenerationJob` 엔티티 (ERD대로): start/run/updateProgress/succeed(folderId)/fail(errorMessage)/isOwnedBy, `QuizGenerationStatus`(PENDING/RUNNING/SUCCEEDED/FAILED)
- **c.** 리포지토리: `QuizFolderRepository`(save/findById), `QuizGenerationJobRepository`(save/findById/markAllUnfinishedAsFailed) — 4파일 패턴, `review/infrastructure/persistence/` 신설. QuizRepository는 이번에 비워둠(cascade로 충분)
- **d.** `review/infrastructure/S3/S3ContentWriter` 포트 + `PrivateS3ContentWriter`(putObject) — `BedrockConfig`에 빈 추가, `app.s3.bucket=${S3_BUCKET}`, 키: `notion/{memberId}/{uuid}.md`
- **e.** `SdkBedrockLlmClient`의 DocumentFormat.PDF 하드코딩(84행 부근)을 URL 확장자 추론으로: `.md`→MD, `.txt`→TXT, 기본 PDF. LlmClient 인터페이스 불변. ReviewService는 `@Qualifier("sdkBedrockLlmClient")` 주입
- **f.** `NotionQuizGenerationService`(별도 빈, `@Async`): job.run → 캐시에서 페이지 제목 조회(라이브 호출 없음, 없으면 NotionPageNotFound) → fetchPageMarkdown(30%) → S3 업로드(50%) → LlmClient(80%) → QuizFolder.create(ownerId, SourceType.NOTION, notionPageId, title, commands) → save → job.succeed. NotionUnauthorized → connection.revoke + job.fail("노션 연결이 해제되었습니다."), 기타(NoValidQuiz 포함) → job.fail(메시지). 단계별 job save = 각각 짧은 트랜잭션(전체 파이프라인을 한 트랜잭션으로 묶지 말 것)
- **g.** `ReviewService.startNotionGeneration(memberId, connectionId, List<String> notionPageIds)`: 동기 검증 원자적(404→403→REVOKED 409→빈 리스트 400→모든 페이지 캐시 존재 확인 404) → **페이지당 job 1개** 생성·저장 → 각각 비동기 발사 → `List<(notionPageId, jobId)>` 반환. `getJob`(404/403). 기존 `generateReview` 스텁·`GenerateReviewQuery.Query` 오타는 이번에 미수정
- **h.** `ReviewController`: POST /notion(202, `GenerateFromNotionRequest(connectionId, List<String> notionPageIds)`), GET /jobs/{jobId} + `QuizGenerationJobNotFoundException`
- 테스트: `NotionQuizGenerationServiceTest`(7개 포트 전부 페이크 — 성공 진행률 궤적/401/NoValidQuiz), `ReviewServiceTest`, `QuizGenerationJobTest`, `ReviewPersistenceTest`(cascade 저장)

### M8. 통합 테스트 + 문서
- `ConnectionApiIntegrationTest`: `@SpringBootTest`+MockMvc, AuthApiIntegrationTest의 로컬 JWKS login 헬퍼 패턴 + 가짜 노션 HttpServer(`@DynamicPropertySource`로 base-url 주입). 비동기 결정성: `@TestConfiguration`에서 `applicationTaskExecutor`를 SyncTaskExecutor로 교체(안 되면 비동기 경로는 application 레이어 페이크 테스트로 한정)
- `ReviewApiIntegrationTest`: LlmClient·S3ContentWriter를 `@TestConfiguration` 페이크로 교체, 202+잡 폴링까지 (실 AWS 호출 금지)
- **변경 기록 문서(필수)**: `docs/changes/2026-07-21-notion-connection.md` — ## 무엇을 / ## 어떻게 / ## 왜 / ## 배포 체크리스트
- 전체 `./gradlew test` green → develop에 `--no-ff` 머지

## 배포 체크리스트에 들어갈 DDL (7테이블)

`notion_connection`(UNIQUE uk member_id+workspace_id), `notion_page`(idx: connection_id / connection_id+parent_id), `notion_oauth_state`, `quiz_folder`, `quiz`(TEXT question/answer), `quiz_generation_job`. VARCHAR(36) UUID PK, 상태류 VARCHAR(20), title VARCHAR(1024).

env: `NOTION_CLIENT_ID`, `NOTION_CLIENT_SECRET`, `NOTION_REDIRECT_URI`(노션 integration에 등록한 URI와 정확히 일치), `S3_BUCKET`. 노션 integration을 Public으로 전환 + redirect URI 등록, 앱은 `moondeuk://connections/notion` 딥링크 처리 필요.

## 검증 방법

1. 단계별: 각 마일스톤 종료 시 해당 테스트 green (`./gradlew test --tests '*connection*'` 등)
2. M7a 회귀 게이트: JPA화 후 기존 `QuizFolderCreateTest`·`QuizEditTest` 무수정 통과
3. 최종: `./gradlew test` 전체 green + `./gradlew build`
4. 수동(선택): 실제 노션 dev integration으로 authorize-url → 브라우저 연동 → 콜백 302 → GET /pages 2계층 확인

## 가정 (구현 중 확인)

- 딥링크 계약 `moondeuk://connections/notion?status=…&connectionId=…&reason=…`은 가정 — 앱 쪽과 다르면 properties만 수정
- 노션 API 버전 2025-09-03 고정(모든 요청에 `Notion-Version: 2025-09-03` 헤더 필수). database 쿼리 계열은 `/v1/data_sources`로 이동한 버전이지만, 우리가 쓰는 endpoint는 search·blocks·databases retrieve·oauth뿐이라 영향 범위는 search 파싱 규칙(M3)에 집약됨
- 연동 직후 /search가 갓 공유된 페이지를 놓칠 수 있음 — 수동 재동기화가 커버
