# Sentry 운영 가이드

> 서버(moondeuk-api)의 에러 추적·성능 추적·알림에 대한 팀 결정을 기록한다. 결정을 바꾸면 이 문서와 코드를 함께 바꾼다.
> 조직: `6e7aa3815074.sentry.io` / 프로젝트: `moondeuk-api` / 환경: `dev`, `prod` (플랜: Team)

## 1. 개요 — 무엇이 어디로 가는가

| 데이터 | 뜻 | 우리 설정 |
|---|---|---|
| **이벤트 → 이슈** | 에러 1건 → 같은 원인끼리 묶인 그룹 | 아래 2장의 규칙대로만 보낸다 |
| **트랜잭션** | HTTP 요청 1건의 성능 기록 | `/api/**`만 기록 (3장) |
| **브레드크럼** | 이벤트 직전의 발자국(INFO/WARN 로그) | `sentry.logging.minimum-breadcrumb-level=info` |
| **environment / release** | 어느 환경·어느 배포에서 났나 | `APP_ENV`, `APP_VERSION`(deploy.yml이 이미지 태그를 주입) |

설정 위치: `application.properties`의 `sentry.*`, 코드: `kr.moondeuk.api.shared.logging.Sentry*`, 예외 보고: `GlobalExceptionHandler`.

| 환경변수 | 기본 | 설명 |
|---|---|---|
| `SENTRY_DSN` | (비움 = SDK 비활성) | 로컬·테스트는 비워 둔다 |
| `APP_ENV` | `dev` | environment |
| `APP_VERSION` | (비움) | release. 배포 파이프라인이 주입 |
| `SENTRY_SEND_PII` | `false` | prod는 반드시 false. dev만 true |
| `SENTRY_TRACES_SAMPLE_RATE` | `0.0` | dev 1.0. prod는 트래픽 보고 조정 |

## 2. 무엇이 이슈가 되는가 (에러 이벤트 정책)

이벤트가 생기는 입구는 세 개다 (지점별 상세는 부록 A).

1. **미처리 예외** — 아무 `@ExceptionHandler`에도 안 잡히고 500으로 흘러나온 예외. Sentry 리졸버(`SentryExceptionResolver`)는 리졸버 체인 **맨 뒤**라, `@ExceptionHandler`가 처리한 예외는 여기까지 오지 않는다.
2. **`log.error(...)`** — 로그백 연동(`sentry.logging.minimum-event-level=error`). ERROR 로그 한 줄이 곧 이벤트 하나다.
3. **핸들러의 명시 보고** — `GlobalExceptionHandler`가 502로 판정한 외부 장애만 `captureException`으로 직접 보낸다.

그 위에 얹은 팀 규칙:

| 상황 | 보고 | 근거 |
|---|---|---|
| 4xx (잘못된 입력·권한·404·409 등 "정상적인 거절") | **안 함** | 핸들러가 처리하고 끝. 알림 노이즈 방지 |
| 502 외부 장애 — `NotionApiException`, `NotionImageRelocationException`, `TokenCountException(PROVIDER_FAILURE)` | **함** — 핸들러가 `captureException` 명시 호출 | 외부 장애도 우리가 알아야 한다. "502로 판정하는 자리에서 보고" (PR #142) |
| 500 (진짜 버그) | 함 — 리졸버가 자동 | |
| 비동기 잡·스케줄러 실패 | 함 — 각 서비스의 `log.error(..., e)` | HTTP 응답이 없으니 로그가 유일한 신호 |

**중복 보고 금지 규칙**: 예외를 던지는 쪽(인프라 클라이언트)은 `log.warn`까지만 — WARN은 브레드크럼으로 이벤트에 딸려간다. `log.error`는 그 예외를 최종적으로 잡는 한 곳에서만. (예: `RestClientNotionApiClient`는 노션 응답 본문을 WARN으로 남기고, 이벤트는 핸들러 또는 `NotionPageSyncService`가 한 번 만든다.)

새 502 예외를 추가하면 `GlobalExceptionHandler`의 해당 핸들러에서 `sentry.captureException(e)`를 호출하고 `GlobalExceptionHandlerTest.외부_장애_센트리_보고`에 케이스를 추가한다. `sentry.exception-resolver-order`로 전역 캡처를 켜지 않는다(4xx 40종을 블랙리스트로 관리하게 됨).

## 3. 트랜잭션(성능) 샘플링

`SentryTracesSampler`: 요청 URI가 **`/api/`로 시작하면 환경별 샘플레이트**, 아니면 **0.0(기록 안 함)**. 요청 컨텍스트가 없는 트랜잭션은 기본값.

왜: prod 트랜잭션의 80%가 `GET /actuator/prometheus`(15초 스크래핑)였고 나머지 상당수가 봇 스캔(`/.env.bak`, `/wp/...`)이라 쿼터를 낭비하고 Failure Rate를 오염시켰다. 봇 경로는 무한히 새로 생기므로 블랙리스트 대신 화이트리스트. 모든 컨트롤러는 `/api/**` 아래에 있다 — 밖에 엔드포인트를 만들면 `SentryTracesSampler.API_PREFIX`를 함께 검토한다. (PR #141)

Failure Rate 해석: 4xx도 "실패"로 센다(Sentry 정의). 우리 거절 응답이 많으면 빨갛게 보이는 게 정상이다.

## 4. 이슈에 붙는 컨텍스트

`SentryMdcContextProcessor`가 **캡처를 호출한 스레드의 MDC**를 읽어 붙인다. MDC는 요청 필터·Brave·잡·워크벤치가 채우고 `mdcTaskDecorator`가 비동기 스레드로 전파하므로 요청·비동기·`log.error`·명시 캡처 경로가 모두 같은 코드로 커버된다. (PR #144)

| MDC 키 | Sentry 필드 | 넣는 곳 |
|---|---|---|
| `userId` (JWT subject = member id) | `user.id` — Users 집계, `user.id:<id>` 검색 | `MdcMemberIdFilter` |
| `traceId` | 태그 `traceId` — Loki 로그와 동일 키로 대조 | Brave `MDCScopeDecorator` |
| `jobId` | 태그 `jobId` | `QuizGenerationService.generateAsync` |
| `workbench_run_id`, `workbench_pipeline` | 태그 | `WorkbenchTraceContext` |

허용 목록 밖의 MDC 키는 태그로 올리지 않는다(전체 MDC는 이미 "MDC" 컨텍스트 블록으로 들어가지만 검색은 안 된다). 새 태그가 필요하면 `SentryMdcContextProcessor.TAG_KEYS`에 추가하고 테스트를 늘린다.

## 5. 개인정보(PII)와 마스킹

- prod는 `send-default-pii=false`. `user.id`는 불투명한 member id라 PII off에서도 붙는다. 이메일·이름은 넣지 않는다.
- `SentryScrubbingConfig`(`beforeSend`)가 모든 환경에서 `Authorization`·쿠키·`token/secret/password` 키를 `[redacted]` 처리한다 (PR #96). dev에서 PII를 켜도 인증 토큰은 나가지 않는다.

## 6. 알림 (Slack) — DEV-436

채널: **`#sentry-alert`** (비공개, Slack-Jira 연동 채널과 분리). Slack 연동 설치는 Sentry 조직 Owner 권한이 필요하고, 비공개 채널은 **Sentry 앱을 채널에 초대(`/invite @Sentry`)** 해야 포스팅된다 — 안 하면 규칙 저장 시 "Channel not found". 규칙의 Slack 액션에는 채널 이름과 함께 채널 ID(`C0BT78QTTEH`)를 넣는다.

Sentry Monitors → Alerts (2026-08-28 생성, 프로젝트 moondeuk-api):

| 규칙 (ID) | WHEN | IF | THEN | 쓰로틀 |
|---|---|---|---|---|
| `[prod] 신규 이슈` (3911323) | A new issue is created | `environment=prod`, event level ≥ error | Slack `#sentry-alert`, 태그 `environment, release, jobId, traceId, user` 표시 | 매번 |
| `[prod] 회귀` (3911328) | A resolved issue regresses | `environment=prod` | 동일 | 매번 |
| `[prod] 급증` (3911342) | An issue escalates (Sentry의 이슈별 기준선 대비 급증 자동 감지) | `environment=prod` | 동일 | 30분 |

- 새 알림 빌더에는 "N분 내 N회" 시간창 조건이 없다(누적 `Issue frequency`만 있음). 티켓의 "10분 내 N회"는 의미상 가장 가까운 `An issue escalates`로 대체했다.
- dev는 Slack 알림 없음(개발 중 소음). Sentry 기본 규칙 "Send a notification for high priority issues"(3777045, 이메일)는 **prod로 환경 제한**해 유지한다.
- Resolved 알림은 보내지 않는다.
- "4xx·예상 예외 미발송"은 규칙이 아니라 2장의 보고 정책이 보장한다.
- 수신 검증: 규칙 1 생성 시 "Send Test Notification"으로 `#sentry-alert` 도착·태그 표시 확인(2026-08-28).

## 7. 운영 절차

1. **알림이 오면**: 이슈 열기 → 태그(`environment`, `release`, `jobId`, `user.id`)와 브레드크럼으로 원인 파악 → Assign.
2. **외부 장애(502)**: 우리 코드 수정이 아니면 원인·조치를 이슈 코멘트에 남기고 Resolve. 재발하면 회귀 알림이 온다.
3. **고쳤으면 Resolve** — "Resolve in next release"를 쓰면 다음 release 태그 이후 재발만 회귀로 잡힌다.
4. **노이즈로 판명**: 코드에서 보고를 끊는다(핸들러에서 캡처 제거 / ERROR→WARN). Sentry 쪽 Ignore/Archive는 임시 조치.
5. 이슈가 **Unassigned로 오래 남지 않게** 한다 — 2026-08 조사에서 24일간 방치된 prod 버그(DEV-453)가 있었다.

## 8. 관련 결정·이력

- PR #86 연동 · #91/#92 검증 엔드포인트 · #96 PII 스크러버
- 2026-08-28 DEV-435 고도화: #141 트랜잭션 샘플러 · #142 502 보고·중복 제거 · #144 MDC 컨텍스트
- DEV-436 Slack 알림 (이 문서 6장)
- 발견된 별건: DEV-452 (IAM `bedrock:CountTokens`), DEV-453 (`notion_page.title` 절단)

---

## 부록 A. 이벤트 발생 지점 인벤토리 (develop `9aa341f`, 2026-08-28 기준)

코드가 바뀌면 이 표도 갱신한다. 확인 명령: `grep -rn 'log\.error(' src/main/java`, `GlobalExceptionHandler`의 `@ExceptionHandler` 목록.

### A-1. 핸들러가 명시 보고하는 502 외부 장애 (동기 요청)

| 예외 | 언제 | 던지는 곳 |
|---|---|---|
| `NotionApiException` | 노션 API 호출 실패(토큰 교환·검색·마크다운·데이터소스 질의, 5xx·레이트리밋·네트워크) | `RestClientNotionApiClient` 9곳 |
| `NotionImageRelocationException` | 노션 이미지 → S3 이관 실패(타임아웃·다운로드·업로드) | `NotionImageRelocator` 6곳 |
| `TokenCountException` (`PROVIDER_FAILURE`만) | Bedrock CountTokens 호출 실패·비정상 응답 | `BedrockConverseTokenCounter:82,87` |

### A-2. `log.error` → 로그백 연동 (23곳)

비동기 잡·스케줄러 (7) — HTTP 응답이 없어 이 로그가 유일한 신호:

| 위치 | 상황 |
|---|---|
| `QuizGenerationService:113` | 파일 단위 퀴즈 생성 실패 (`catch Exception` — Bedrock·S3·파싱·NoValidQuiz 등 전부 흡수) |
| `QuizGenerationService:147` | 폴더 생성 실패 (`requireValidChoices` 불량 등) |
| `NotionPageSyncService:78` | 노션 페이지 수집 실패 (DEV-453 title 절단이 이 경로) |
| `WorkbenchRunService:134,168,180` | 워크벤치 실행 / 파이프라인 / 실행 파일 저장 실패 |
| `MemberPurgeScheduler:40` | 회원 하드 삭제 실패(다음 배치 재시도) |

인프라 클라이언트 (15) — 예외를 던지기 전에 ERROR를 찍는 곳:

| 위치 | 상황 |
|---|---|
| `SdkBedrockLlmClient:226,230,323,326,375,378,511,514` | Bedrock 호출 실패(HTTP 에러 / 연결 실패) — 요약·생성·중요도 평가·기타 4경로 × 2 |
| `SdkBedrockLlmClient:420,644` | LLM 응답 JSON 파싱 실패 |
| `SdkBedrockLlmClient:630` | LLM 응답에 텍스트 없음(중단 사유 기록) |
| `TitanEmbeddingClient:86,89` | 임베딩 호출 실패 / 연결 실패 |
| `PrivateS3ContentReader:49,52` | S3 다운로드 실패 |

요청 경로 (1):

| 위치 | 상황 |
|---|---|
| `NotionOauthController:63` | 노션 OAuth 콜백 처리 실패(`InvalidOauthStateException` 포함) |

> ⚠️ 알려진 중복: 인프라 클라이언트 15곳은 ERROR를 찍고 예외를 던지고, 그 예외를 비동기 잡이 다시 `log.error`로 잡는다(`QuizGenerationService:113` 등). Bedrock 장애 1건 = 이벤트 2건. 2장의 "중복 보고 금지 규칙"(던지는 쪽은 WARN)을 Bedrock·S3·Titan 클라이언트에도 적용하는 것이 후속 후보.

### A-3. 미처리 예외 → 500 → `SentryExceptionResolver` 자동 보고

`GlobalExceptionHandler`·`ExamExceptionHandler` 어디에도 핸들러가 없는 커스텀 예외. 요청 스레드에서 터지면 500으로 나가며 자동 보고된다.

| 예외 | 비고 |
|---|---|
| `InvalidEmailException`, `UnsupportedLoginProviderException` | 인증 입력 문제인데 500으로 나감 — 400 매핑 검토 후보 |
| `S3DownloadException`, `S3UploadException` | 동기 경로(토큰 미리보기 등)에서 나면 500 — 502 매핑 검토 후보 |
| `BedrockApiException`, `AiResponseException`, `QuizJsonParseException`, `NoValidQuizException`, `EmptyQuizSourceException`, `InvalidQuizChoicesException` | 주로 비동기 잡 안에서 나서 A-2로 흡수. 동기 경로(적층 미리보기·워크벤치 API)에서 나면 500 |
| 그 외 모든 `RuntimeException`·NPE 등 | 진짜 버그 |

### A-4. 보고하지 않는 것 (의도)

- `GlobalExceptionHandler`가 4xx/409로 처리하는 43종: `*NotFoundException`(404), `*AccessDeniedException`(403), `InsufficientCreditException`(403), `SourceSizeLimitExceededException`·`LlmInputTokenLimitExceededException`·`Pdf*Exception`·`UnsupportedFileTypeException`(400), `ConnectionSyncInProgressException`·`TermsVersionMismatchException`·`ReviewCard*`(409), `InvalidIdToken/RefreshTokenException`(401), `TokenCountException`의 `UNSUPPORTED_MODEL_OR_INPUT`/`INVALID_MEDIA`(400) 등.
- `ExamExceptionHandler`가 처리하는 7종(`Exam*`, `EmptyExamCreation`, `InvalidChoice`, `QuestionAlreadyAnswered`).
- `NotionUnauthorizedException` — 수집 서비스가 잡아 연동을 REVOKED로 전환(4곳 catch). 이벤트 아님.

### A-5. 후속 후보 (Jira 등록됨, 2026-08-28)

1. **DEV-456** 인프라 클라이언트(Bedrock·S3·Titan)의 ERROR → WARN 정리 — 이벤트 중복 제거 (A-2 참고)
2. **DEV-454** `InvalidEmailException`·`UnsupportedLoginProviderException` 500 → 400 매핑 — prod 알림 노이즈 1순위
3. **DEV-455** `S3DownloadException`·`S3UploadException` 동기 경로 502 매핑 + 핸들러 보고

권장 순서: DEV-454 → DEV-455 → DEV-456 (노이즈 제거 → 정책 일관성 → 중복 정리)
