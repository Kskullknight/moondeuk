# moondeuk API 스펙

이 문서는 `moondeuk/api` 백엔드가 **실제로 구현한** REST API를 협업자(프론트/앱) 관점에서 정리한 것입니다.
경로·상태코드·필드명은 모두 컨트롤러와 DTO(`record`) 정의, 통합 테스트를 근거로 작성되었습니다.

---

## 1. 개요

- **Base URL**: 환경별 호스트 (예: `http://localhost:8080`)
- **공통 Content-Type**: `application/json` (요청/응답 모두). 에러는 `application/problem+json`
- **인증**: 자체 발급 JWT를 `Authorization: Bearer <accessToken>` 헤더로 전달
- **도메인 9개**
  - **Auth** (`/api/auth/*`) — 구글·애플 로그인, 토큰 재발급/로그아웃
  - **Members** (`/api/members/*`) — 온보딩·약관 동의·탈퇴/복구
  - **Connections** (`/api/connections/*`, `/api/content/sources/notion/*`) — 노션 워크스페이스 연동·페이지 조회
  - **Content** (`/api/content/*`) — 노션 페이지·파일을 S3에 저장해 복습 생성에 쓸 **콘텐츠(파일)** 를 만든다
  - **Reviews** (`/api/reviews/*`) — 콘텐츠(파일) 기반 퀴즈(복습) 비동기 생성·조회, 오늘의 복습, FSRS 채점, 홈 복습 요약, 반복 모드 연습 큐, 폴더 큐
  - **Quiz Folders** (`/api/quiz-folders/*`) — 생성된 퀴즈 폴더·퀴즈의 관리(조회·수동 추가·수정·삭제·활성/비활성)
  - **Exam** (`/api/exams/*`) — 폴더(복습 묶음)로 시험 세션을 만들어 풀이·채점
  - **Billing·Credits** (`/api/members/me/entitlement`, `/api/members/me/credits`) — 플랜(무료/구독)과 생성 재화(크레딧 잔액·내역, 구독 쿼터) 조회
  - **Invites** (`/api/invites/*`) — 친구 초대 코드 발급·공유 링크·귀속(크레딧 보상)

> 퀴즈(복습) 생성은 **비동기 잡(job) 모델**입니다. 생성 요청은 `202 Accepted`로 즉시 **폴더별** `jobId`를 돌려주고, 클라이언트가 `GET /api/reviews/jobs/{jobId}`로 폴링해 완료를 확인합니다. 생성의 입력은 노션 페이지가 아니라 **업로드된 콘텐츠(파일) ID**(`Content` 도메인이 발급)입니다.

---

## 2. 인증 (Authentication)

- **방식**: OAuth2 Resource Server + 자체 발급 JWT (RS256, RSA 키쌍)
- **요청 헤더**: 인증이 필요한 모든 엔드포인트에 `Authorization: Bearer <accessToken>`
- **토큰 종류**
  - `accessToken` — JWT. `subject`가 `memberId`. 짧은 만료(TTL, 예: 15분)
  - `refreshToken` — 랜덤 문자열. 서버는 **원문을 저장하지 않고 SHA-256 해시만 저장**하며, 재발급 시 **회전(rotate)** 됩니다(이전 토큰 폐기)
- **로그인 → 사용 → 갱신 → 로그아웃 흐름**
  1. `POST /api/auth/google`(구글 `idToken`) 또는 `POST /api/auth/apple`(애플 identity token) 전달 → `accessToken` + `refreshToken` 수령
  2. 보호된 API 호출 시 `accessToken`을 Bearer 헤더로 전달
  3. `accessToken` 만료 시 `POST /api/auth/refresh` 로 새 토큰쌍 발급(회전)
  4. `POST /api/auth/logout` 으로 `refreshToken` 폐기
- **인증 불필요(permitAll) 경로**
  - `/api/auth/**` (google, apple, refresh, logout)
  - `/api/connections/notion/callback` (브라우저가 토큰 없이 도착하는 노션 OAuth 리다이렉트)
  - 인프라/문서 경로: `/actuator/health`, `/swagger-ui/**`·`/swagger-ui.html`, `/v3/api-docs/**`·`/v3/api-docs.yaml` (Swagger UI 자체는 `dev` 프로파일에서만 마운트)
- 그 외 모든 경로는 유효한 `accessToken` 이 없으면 **Spring Security가 기본 401** 을 반환합니다.
- **회원 상태에 따른 전역 차단** (인증을 통과해도 회원 상태를 검사해 차단합니다)
  - **탈퇴 회원**: 잔여 액세스 토큰으로 접근하면 `401` + `{"code":"MEMBER_WITHDRAWN"}`. 예외: `/api/auth/**`, `PATCH /api/members/me/restore`(복구 흐름)
  - **약관 미동의 회원**: 일반 API 접근 시 `403` + `{"code":"TERMS_NOT_AGREED"}`. 클라이언트는 이 코드를 받으면 약관 동의 화면으로 보냅니다. 예외(미동의 상태에서도 허용): `/api/auth/**`, `/api/members/me/terms/**`(동의 경로), `DELETE /api/members/me`(탈퇴), `PATCH /api/members/me/restore`(복구)
  - 차단 기준은 **동의 여부(불리언)** 입니다. 약관 개정(버전 상향) 시 재동의 유도는 로그인 응답의 `termsAgreed=false` 분기로 이루어지며, 재로그인 없이 오래 유지되는 세션을 위해 **앱 시작 시 `GET /api/members/me/terms` 호출을 권장**합니다.

---

## 3. 엔드포인트

### 3.1 인증 (Auth)

#### POST /api/auth/google
구글 `idToken` 으로 로그인/회원가입 후 서비스 토큰쌍을 발급한다. (신규 가입도 이 엔드포인트가 처리)
- 인증: **불필요**
- 성공 상태코드: **200**

요청 필드

| 필드    | 타입   | 필수 | 설명                       |
|---------|--------|------|----------------------------|
| idToken | string | O    | 구글에서 받은 ID 토큰(JWT) |

요청 예시
```json
{ "idToken": "eyJhbGciOiJSUzI1NiIsImtpZCI6..." }
```

응답 필드

| 필드             | 타입    | 설명                                    |
|------------------|---------|-----------------------------------------|
| accessToken      | string  | 서비스 액세스 토큰(JWT)                 |
| refreshToken     | string  | 서비스 리프레시 토큰                    |
| onboardCompleted | boolean | 온보딩 완료 여부(신규 가입자는 `false`) |
| deleted          | boolean | 탈퇴(soft delete) 상태 여부. `true`면 복구(`PATCH /api/members/me/restore`) 또는 안내 화면으로 분기한다 |
| termsAgreed      | boolean | **현재 버전** 약관 동의 여부. `false`(미동의 또는 약관 개정)면 약관 동의 화면을 노출한다(→ `GET /api/members/me/terms`) |

응답 예시 (200)
```json
{
  "accessToken": "eyJ...",
  "refreshToken": "b1f3...e9",
  "onboardCompleted": false,
  "deleted": false,
  "termsAgreed": false
}
```

주요 에러

| 상태 | 상황                       |
|------|----------------------------|
| 401  | 위조/유효하지 않은 ID 토큰 |

---

#### POST /api/auth/apple
애플 identity token으로 로그인/회원가입 후 서비스 토큰쌍을 발급한다. (신규 가입도 이 엔드포인트가 처리)
- 인증: **불필요**
- 성공 상태코드: **200**

요청 필드

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| idToken | string | O | Sign in with Apple로 발급받은 identity token(JWT) |
| authorizationCode | string | - | 애플 authorization code. 전달하면 서버가 **로그인 시점에 refresh token으로 교환해 보관**했다가 탈퇴 시 애플 연결 해제(revoke)에 사용한다(5분 내 만료라 로그인 직후 교환 필요). 교환·revoke 는 토큰이 발급된 client_id(앱 번들 ID 또는 웹 서비스 ID)로 한다 |
| agreedTermsVersion | string | - | 사용자가 동의한 약관 버전. 신규 가입 시 현재 버전과 일치해야 한다 |
| nonce | string | △ | 인가 요청 전에 앱이 만든 nonce **원문**. 서버가 `sha256(nonce)`(소문자 hex)를 identity token 의 `nonce` 클레임과 대조한다. **애플 웹 로그인(Android, 서비스 ID `kr.moondeuk.signin`) 토큰은 필수**, iOS(번들 ID) 토큰은 보낼 때만 검증한다 |

요청 예시
```json
{ "idToken": "eyJraWQiOiJXNldjT0tC...", "authorizationCode": "c1a2b3..." }
```

요청 예시 (Android — 애플 웹 로그인)
```json
{ "idToken": "eyJraWQiOiJXNldjT0tC...", "authorizationCode": "c1a2b3...", "nonce": "q8Zt...원문" }
```

응답: `LoginResponse` — `POST /api/auth/google` 응답과 **동일 구조** (`accessToken`·`refreshToken`·`onboardCompleted`·`deleted`·`termsAgreed`)

같은 개발자 팀의 애플 `sub` 는 앱·웹이 같아서, Android 에서 애플 웹 로그인으로 들어와도 iOS 에서 애플로 가입한 회원과 **같은 계정**이 된다.

주요 에러

| 상태 | 상황 |
|---|---|
| 401 | 위조/유효하지 않은 애플 identity token, 또는 nonce 누락(웹 로그인 토큰)·불일치 |

---

#### POST /api/auth/apple/callback
Android 애플 웹 로그인의 `redirect_uri`. 애플이 `response_mode=form_post` 로 결과를 이 주소에 POST 하면, 서버는 **검증 없이** 값을 앱 딥링크 `moondeuk://auth/apple` 에 담아 앱 복귀 HTML 페이지(자동 이동 + "문득 앱으로 돌아가기" 버튼)로 돌려준다. 노션 연동 콜백과 같은 방식.
- 호출 주체: **애플**(브라우저 form POST) — 앱이 직접 부르지 않는다
- 인증: **불필요**
- 성공 상태코드: **200** (`text/html`, 성공·실패 모두)

애플이 보내는 폼 필드: `id_token`, `code`, `state`, `user`(첫 동의 때만, 서버는 사용 안 함) 또는 `error`

앱으로 넘어가는 딥링크 (값은 URL 인코딩, 공백은 `%20`)

| 경우 | 딥링크 |
|---|---|
| 성공 | `moondeuk://auth/apple?status=success&idToken=<id_token>&authorizationCode=<code>&state=<state>` |
| 애플 오류(사용자 취소 등) | `moondeuk://auth/apple?status=error&reason=<애플 error, 예: user_cancelled_authorize>&state=<state>` |
| 토큰 없음 | `moondeuk://auth/apple?status=error&reason=missing_token` |

앱 흐름 (Android)
1. `rawNonce`·`state` 를 만들고 Custom Tab 으로 연다:
   `https://appleid.apple.com/auth/authorize?client_id=kr.moondeuk.signin&redirect_uri=<API>/api/auth/apple/callback&response_type=code%20id_token&response_mode=form_post&scope=name%20email&state=<state>&nonce=<sha256hex(rawNonce)>`
2. 딥링크를 받으면 `state` 가 보낸 값과 같은지 확인한다(다르면 버린다).
3. `POST /api/auth/apple` 에 `idToken`·`authorizationCode`·`nonce: rawNonce`(+ 신규면 `agreedTermsVersion`)를 보낸다.

---

#### POST /api/auth/refresh
리프레시 토큰으로 새 토큰쌍을 발급한다. 발급 시 기존 리프레시 토큰은 폐기된다(회전).
- 인증: **불필요** (body의 refreshToken으로 검증)
- 성공 상태코드: **200**

요청 필드

| 필드         | 타입   | 필수 | 설명                   |
|--------------|--------|------|------------------------|
| refreshToken | string | O    | 발급받은 리프레시 토큰 |

요청 예시
```json
{ "refreshToken": "b1f3...e9" }
```

응답 필드

| 필드         | 타입   | 설명                     |
|--------------|--------|--------------------------|
| accessToken  | string | 새 액세스 토큰           |
| refreshToken | string | 새 리프레시 토큰(회전됨) |

응답 예시 (200)
```json
{ "accessToken": "eyJ...", "refreshToken": "9c2a...4d" }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 401 | 만료·무효·이미 회전되어 재사용된 리프레시 토큰 |

---

#### POST /api/auth/logout
리프레시 토큰을 폐기한다. 멱등하며, 존재하지 않는 토큰이어도 성공(204)한다.
- 인증: **불필요**
- 성공 상태코드: **204 No Content** (응답 body 없음)

요청 필드

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| refreshToken | string | O | 폐기할 리프레시 토큰 |

요청 예시
```json
{ "refreshToken": "b1f3...e9" }
```

응답: body 없음 (204)

---

### 3.2 노션 커넥션 (Connections)

#### GET /api/connections
로그인한 회원이 연결한 노션 워크스페이스 목록을 반환한다.
- 인증: **필요**
- 성공 상태코드: **200**

응답: `ConnectionResponse` 배열

| 필드 | 타입 | 설명 |
|---|---|---|
| connectionId | string | 커넥션 식별자(이후 sync/search/생성 API에 사용) |
| workspaceId | string | 노션 워크스페이스 ID |
| workspaceName | string | 노션 워크스페이스 이름 |
| pageCount | number | 캐시된(접근 허용된) 노션 페이지 수. 동기화 완료 전에는 `0` |
| syncStatus | string | 페이지 캐시 동기화 상태 — `NEVER_SYNCED` / `IN_PROGRESS` / `COMPLETED` / `FAILED`. `COMPLETED` 가 아니면 `pageCount` 는 미확정이므로 앱은 "확인 중"으로 표시하고 재조회한다 |

응답 예시 (200)
```json
[
  { "connectionId": "conn-1", "workspaceId": "ws-1", "workspaceName": "내 워크스페이스", "pageCount": 12, "syncStatus": "COMPLETED" }
]
```

---

#### GET /api/connections/notion/authorize-url
노션 OAuth 인가 URL을 발급한다. 앱은 이 URL을 브라우저/웹뷰로 열어 사용자 동의를 받는다.
- 인증: **필요**
- 성공 상태코드: **200**

응답 필드

| 필드 | 타입 | 설명 |
|---|---|---|
| authorizeUrl | string | 노션 인가 URL. CSRF 방지용 `state` 파라미터가 포함됨 |

응답 예시 (200)
```json
{ "authorizeUrl": "https://api.notion.com/v1/oauth/authorize?client_id=...&state=abc123&..." }
```

---

#### GET /api/connections/notion/callback
노션이 사용자 동의 후 리다이렉트하는 콜백. **앱이 직접 호출하지 않으며**, 브라우저가 도착하는 전용 경로다.
- 인증: **불필요** (permitAll)
- 성공/실패 모두 **200 OK + 앱 복귀 HTML 페이지**(`text/html;charset=UTF-8`)를 반환한다. 페이지에는 결과를 담은 앱 딥링크로의 **자동 이동 스크립트 + 수동 복귀 버튼**이 들어 있다. 예외를 body로 노출하지 않는다.

> 302 리다이렉트가 아닌 이유: WebKit(iOS 26 확인)이 사용자 제스처 없는 커스텀 스킴 리다이렉트를 다운로드로 강등하는 경우가 있어, 페이지를 거쳐 딥링크로 이동한다.

쿼리 파라미터

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| code | query | string | - | 노션 authorization code |
| state | query | string | - | authorize-url에서 발급한 state |
| error | query | string | - | 사용자가 거부한 경우 노션이 전달 |

딥링크 쿼리 (딥링크 예: `moondeuk://connections/notion?...`)

| 상황 | 쿼리 |
|---|---|
| 성공 | `?status=success&connectionId=<id>` |
| 사용자 거부 / code·state 누락 | `?status=error&reason=denied` |
| 알 수 없는 state | `?status=error&reason=invalid_state` |
| 토큰 교환 실패 | `?status=error&reason=notion_error` |

> 콜백 성공 시 서버가 곧바로 해당 커넥션의 페이지 수집(sync)을 비동기로 시작한다.

---

#### POST /api/connections/{connectionId}/sync
지정한 커넥션의 노션 페이지를 다시 수집(재동기화)한다. 비동기로 시작만 하고 즉시 반환한다.
- 인증: **필요**
- 성공 상태코드: **202 Accepted** (응답 body 없음)

경로 파라미터

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| connectionId | path | string | O | 커넥션 식별자 |

응답: body 없음 (202). 수집 진행 상태는 `GET /api/content/sources/notion/items` 의 `status` 로 확인.

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 남의 커넥션 접근 |
| 404 | 존재하지 않는 커넥션 |
| 409 | 이미 수집 진행 중 / 연결이 해제됨 |

---

#### DELETE /api/connections/{connectionId}
연동을 해제하고 저장된 노션 토큰과 페이지 캐시를 삭제한다. **그 연동으로 만든 콘텐츠·퀴즈 폴더는 유지된다.** 없는 ID와 남의 연동은 모두 **404로 위장**한다(소유권 노출 방지).
- 인증: **필요**
- 성공 상태코드: **204 No Content** (응답 body 없음)

경로 파라미터

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| connectionId | path | string | O | 커넥션 식별자 |

주요 에러

| 상태 | 상황 |
|---|---|
| 404 | 연동이 없거나 내 연동이 아님 |

---

#### GET /api/connections/{connectionId}/pages/search
커넥션 내 노션 페이지를 실시간 검색한다(노션 API 직접 호출, 평면 목록).
- 인증: **필요**
- 성공 상태코드: **200**
- 아래 items 목록과 **동일한 포함 범위**가 적용된다 — 휴지통(`in_trash`) 페이지와 데이터베이스 컨테이너만 빠지고, 블록에 중첩된 페이지·DB 행 페이지도 검색 결과에 나온다.
- 단, 실시간 검색은 노션 search 인덱스를 그대로 타므로 **최근 공유된 페이지(특히 새로 권한을 준 데이터베이스의 행 페이지)는 인덱스 반영 전까지 안 나올 수 있다.** 확실한 목록이 필요하면 sync 후 items 목록을 사용한다.

경로/쿼리 파라미터

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| connectionId | path | string | O | 커넥션 식별자 |
| query | query | string | O | 검색어 |

응답 필드: `{ pages: PageResponse[] }`

| 필드 | 타입 | 설명 |
|---|---|---|
| pages[].id | string | 노션 원본 페이지 id (그대로 퀴즈 생성 요청에 사용) |
| pages[].title | string | 페이지 제목 |
| pages[].icon | string \| null | 이모지 아이콘. 이모지가 없으면 `null` |

응답 예시 (200)
```json
{
  "pages": [
    { "id": "root-1", "title": "루트 페이지", "icon": "📄" },
    { "id": "child-1", "title": "자식 페이지", "icon": null }
  ]
}
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | 빈 검색어 |
| 403 | 남의 커넥션 접근 |
| 404 | 존재하지 않는 커넥션 |
| 409 | 연결이 해제됨(노션 401 → 커넥션 REVOKED 처리) |
| 502 | 노션 API 호출 실패 |

---

#### GET /api/content/sources/notion/items
수집(sync)되어 캐시된 노션 페이지 목록을 **계층 없는 평탄 목록 + offset 페이지네이션**으로 반환한다. (URL은 content 네임스페이스지만 connection 도메인이 구현)
- 인증: **필요**
- 성공 상태코드: **200**

**포함 범위**

권한 있는 **모든 페이지**가 항목이다 — 블록(토글·컬럼·콜아웃)에 중첩된 페이지, 깊은 계층의 페이지, 데이터베이스의 행(row) 페이지 모두 일반 페이지와 동일하게 포함된다. 제외되는 것은 다음 둘뿐이다.

- **휴지통 페이지** (`in_trash`)
- **데이터베이스 컨테이너** (노션 search 의 `data_source` 객체) — 목록의 항목이 아니며, 행 페이지가 개별 항목으로 온다
- **접근 불가(404) 데이터베이스** — 수집 중 확장 질의가 404 를 받으면 그 데이터베이스만 건너뛴다(로그 기록)

데이터베이스의 행 페이지는 search 인덱스에 의존하지 않는다 — 수집(sync)이 search 결과의 `data_source` 마다 `POST /v1/data_sources/{id}/query` 를 직접 호출해 행 페이지를 수집·병합하므로, **권한을 방금 추가한 데이터베이스도 sync 직후 목록에 나온다.** Wiki 안에 중첩된 데이터베이스도 재귀적으로 질의한다.

정렬은 **제목 오름차순, 제목이 같으면 노션 페이지 id 오름차순**으로 고정되어 offset 페이지 경계가 결정적이다. 수집 중 노션이 부분 결과 표시(`request_status.incomplete_reason`)를 보내면 그 수집은 `FAILED` 로 기록된다 — 불완전한 목록을 정상 수집으로 저장하지 않는다. 데이터소스 확장 질의의 실패(접근 불가 404 제외)와 질의 호출 예산(수집당 200회) 소진도 마찬가지로 `FAILED` 다. 수집이 실패하면 **기존 캐시 목록은 그대로 보존된다.**

쿼리 파라미터

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| connectionId | query | string | - | 생략 가능. 회원의 커넥션이 하나뿐이면 자동 선택 |
| page | query | int | - | 페이지 번호(0부터). 기본 0 |
| size | query | int | - | 페이지 크기(1~200). 기본 100 |

응답 필드: `{ status, items, page, size, totalElements, hasNext }` 봉투

| 필드 | 타입 | 설명 |
|---|---|---|
| status | `SyncStatus` | 수집 상태 (NEVER_SYNCED / IN_PROGRESS / COMPLETED / FAILED) |
| items[].id | string | 페이지의 노션 원본 id (그대로 퀴즈 생성 요청에 사용) |
| items[].title | string | 페이지 제목 |
| page | int | 현재 페이지 번호(0부터) |
| size | int | 요청한 페이지 크기 |
| totalElements | long | 전체 항목 수 |
| hasNext | boolean | 다음 페이지 존재 여부 |

응답 예시 (200)
```json
{
  "status": "COMPLETED",
  "items": [
    { "id": "root-1", "title": "루트 페이지" },
    { "id": "child-1", "title": "자식 페이지" }
  ],
  "page": 0,
  "size": 100,
  "totalElements": 2,
  "hasNext": false
}
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | 커넥션이 여러 개인데 `connectionId` 를 생략 / `page` 가 음수 / `size` 가 1~200 범위 밖 |
| 403 | 남의 커넥션 접근 |
| 404 | 존재하지 않는 커넥션 |
| 409 | 회원에게 연결된 커넥션이 없음 |

`status` 값 (`SyncStatus`) — 노션 페이지 수집 상태

| 값 | 의미 |
|---|---|
| `NEVER_SYNCED` | 한 번도 수집한 적 없음 |
| `IN_PROGRESS` | 수집 진행 중 |
| `COMPLETED` | 수집 완료 |
| `FAILED` | 수집 실패 |

---

### 3.3 콘텐츠 업로드 (Content)

노션 페이지 또는 파일(md·pdf·txt·doc·docx·ppt·pptx)을 S3에 저장하고, 복습 생성(`POST /api/reviews`)의 입력이 되는 **콘텐츠(파일)** 를 만든다. 세 엔드포인트 모두 성공 시 **201 Created**.

> **소스 크기 제한(DEV-261)**: 파일·노션 공통으로 소스 하나당 **31,457,280바이트(30MB)** 를 넘을 수 없다. 기준값은 서버 설정(`app.content.upload.max-source-size-bytes`, 환경변수 `MAX_SOURCE_SIZE_BYTES`)으로 배포 없이 조정된다.

> **허용 형식(DEV-475)**: `md`·`pdf`·`txt`·`doc`·`docx`·`ppt`·`pptx`. txt·doc·docx는 올린 원본이 그대로 저장되고 퀴즈 생성 시 모델에 네이티브 문서로 전달된다(서버가 텍스트로 바꾸지 않음). 손상된 doc·docx는 업로드는 통과하고 **퀴즈 생성 요청 시점**에 400으로 거부된다. ppt·pptx는 `complete` 시점에 렌더링 PDF로 변환되어 저장된다(아래 `complete` 참조).

**업로드 제한 에러 코드** — 아래 400 에러는 RFC 9457 ProblemDetail 기본 필드에 더해 클라이언트가 안내 문구를 조립할 수 있는 추가 프로퍼티를 내린다.

| code | 상황 | 추가 프로퍼티 |
|---|---|---|
| `SOURCE_SIZE_EXCEEDED` | 소스(파일·노션 페이지) 크기가 한도 초과 | `limit`(허용 바이트), `actual`(실제 바이트) |
| `UNSUPPORTED_FILE_TYPE` | 허용되지 않은 확장자 | `fileName`(요청 파일명), `allowedExtensions`(허용 확장자 배열, 예: `["md","pdf","txt","doc","docx","ppt","pptx"]`) |

크기 초과는 **소스 종류와 무관하게 같은 `code`** 를 쓰고, 사람이 읽는 `detail` 문구만 달라진다(파일 → "파일 크기가…", 노션 → "노션 페이지 크기가…"). 클라이언트는 호출한 엔드포인트로 소스를 이미 알 수 있으므로 `code` 분기는 하나면 된다.

에러 응답 예시 (400 — presign)
```json
{
  "type": "about:blank", "title": "Bad Request", "status": 400,
  "detail": "파일 크기가 업로드 한도를 초과했습니다. actual=33554432, limit=31457280",
  "instance": "/api/content/files/presign",
  "code": "SOURCE_SIZE_EXCEEDED", "limit": 31457280, "actual": 33554432
}
```

#### POST /api/content/notion
선택한 노션 페이지의 마크다운을 서버가 가져와 S3에 저장하고 콘텐츠를 생성한다. **같은 페이지를 다시 업로드하면 새 콘텐츠를 만들지 않고 기존 콘텐츠를 최신 내용으로 덮어쓰며, 같은 `fileId` 를 반환한다**(멱등).
- 인증: **필요**
- 성공 상태코드: **201 Created** (재업로드 갱신도 동일)

요청 필드

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| connectionId | string | O | 노션 연동 ID |
| notionPageId | string | O | 업로드할 노션 페이지 ID (`items`/`search` 응답의 `id`) |

요청 예시
```json
{ "connectionId": "conn-1", "notionPageId": "root-1" }
```

응답 필드: `ContentResponse`

| 필드 | 타입 | 설명 |
|---|---|---|
| fileId | string | 저장된 콘텐츠(파일) ID — 복습 생성 요청의 `fileIds` 에 사용 |
| name | string | 콘텐츠 이름(노션 페이지 제목 또는 원본 파일명) |
| fileType | `FileType` | 파일 형식 (`MD` / `PDF`) |
| url | string | S3 저장 URL |
| credits | number | 이 파일로 퀴즈를 만들 때 차감되는 크레딧(DEV-645) — 업로드 때 잰 LLM 입력 토큰 ⌈토큰÷1만⌉, 최소 1. `POST /api/reviews` 는 같은 값으로 차감한다(프리미엄은 무차감). 크레딧 확인 모달은 선택한 파일들의 `credits` 합계로 안내한다 |

응답 예시 (201)
```json
{ "fileId": "file-1", "name": "루트 페이지", "fileType": "MD", "url": "https://.../file-1.md", "credits": 1 }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | 노션 페이지에 학습할 콘텐츠가 없음(본문 블록이 비어 있음) — `code=NOTION_PAGE_EMPTY`, `detail` "…콘텐츠가 없습니다". 사용자가 다른 페이지를 골라야 하며 재시도로는 해결되지 않음 |
| 400 | 페이지 마크다운이 크기 한도 초과 — `code=SOURCE_SIZE_EXCEEDED`, `limit`·`actual` 포함. 기존 콘텐츠는 보존됨 |
| 400 | 연결이 접근하지 못한 블록이 남음 — `code=NOTION_PAGE_INCOMPLETE`, `inaccessibleUrls`(최대 10)·`unresolvedCount` 포함. 사용자가 노션에서 해당 페이지를 연결에 추가해야 하며 재시도로는 해결되지 않음 |
| 400 | 토큰 측정 중 문서를 읽을 수 없음 — `code=SOURCE_PARSE_FAILED`, `fileId`·`fileName` 포함 |
| 403 | 남의 연동 접근 |
| 404 | 연동 또는 노션 페이지를 찾을 수 없음 |
| 409 | 연동이 폐기됨 |
| 502 | 노션 API 호출 실패 / 이미지 이관 실패 — 후자는 `code=NOTION_IMAGE_RELOCATION_FAILED`, `reason`(`download_failed`·`upload_failed`·`timeout`)·`imageOrder` 포함 |
| 502 | 페이지 마크다운을 S3에 저장하지 못함 — `code=STORAGE_FAILED`. 재시도 가능(키가 결정적이라 재시도가 덮어씀) |
| 502 | 토큰 계산 provider 호출 실패 — `code=TOKEN_COUNT_FAILED`(`failureType=PROVIDER_FAILURE`). 재시도 안내. 콘텐츠는 토큰 없이 남아 그대로는 생성할 수 없고(409), 다시 가져오면 해소된다 |

---

#### POST /api/content/files/presign
파일(md·pdf·txt·doc·docx·ppt·pptx)을 S3에 **직접 PUT** 할 수 있는 프리사인드 URL을 발급한다. 이 시점엔 DB에 저장하지 않고, `complete` 호출 때 확정한다.
- 인증: **필요**
- 성공 상태코드: **201 Created**

요청 필드

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| fileName | string | O | 원본 파일명. 확장자로 형식 검증(md·pdf·txt·doc·docx·ppt·pptx 허용, 대소문자 무관) |
| contentType | string | O | 업로드할 파일의 Content-Type. 서명에 바인딩되므로 실제 PUT 시 헤더가 일치해야 함 |
| fileSize | long | O | 업로드할 파일의 바이트 크기. 한도 검증 후 서명(`Content-Length`)에 바인딩되므로 **실제 PUT 바디 크기와 일치해야 함**(다르면 S3가 서명 불일치로 거부) |

> ⚠️ **Breaking change(DEV-261)**: `fileSize` 는 필수다. 누락하거나 0 이하이면 400.

요청 예시
```json
{ "fileName": "lecture.pdf", "contentType": "application/pdf", "fileSize": 2048576 }
```

응답 필드: `PresignUploadResponse`

| 필드 | 타입 | 설명 |
|---|---|---|
| contentId | string | 발급된 콘텐츠 ID — `complete` 호출 시 그대로 전달 |
| uploadUrl | string | 이 URL로 파일 바이트를 PUT (요청 시 준 `contentType` 을 `Content-Type` 헤더로) |
| expiresInSeconds | long | URL 만료까지 남은 초(기본 300초) |

응답 예시 (201)
```json
{ "contentId": "content-1", "uploadUrl": "https://s3.../content-1?X-Amz-...", "expiresInSeconds": 300 }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | 지원하지 않는 파일 형식(허용 확장자 외) — `code=UNSUPPORTED_FILE_TYPE`, `fileName`·`allowedExtensions` 포함 |
| 400 | `fileSize` 누락 또는 0 이하 |
| 400 | `fileSize` 가 크기 한도 초과 — `code=SOURCE_SIZE_EXCEEDED`, `limit`·`actual` 포함 (업로드 시작 전 거부) |

> **클라이언트 흐름**: `presign` → 받은 `uploadUrl` 로 파일을 **S3에 직접 `PUT`**(같은 `Content-Type` 헤더) → `complete` 로 확정.

---

#### POST /api/content/files/{contentId}/complete
S3에 올린 파일의 존재를 검증하고 콘텐츠를 생성(DB 확정)한다.
- 인증: **필요**
- 성공 상태코드: **201 Created**

경로/요청 필드

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| contentId | path | string | O | `presign` 이 발급한 콘텐츠 ID |
| fileName | body | string | O | `presign` 때와 동일한 원본 파일명 |

요청 예시
```json
{ "fileName": "lecture.pdf" }
```

응답 필드: `ContentResponse` (위 `POST /api/content/notion` 과 동일 구조)

응답 예시 (201)
```json
{ "fileId": "content-1", "name": "lecture.pdf", "fileType": "PDF", "url": "https://.../content-1.pdf", "credits": 3 }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | 업로드된 파일을 S3에서 찾을 수 없음(PUT 누락/만료) 또는 업로드된 파일이 0바이트로 비어 있음 |
| 400 | 실제 업로드된 크기가 한도 초과 — `code=SOURCE_SIZE_EXCEEDED`, `limit`·`actual` 포함 |
| 400 | ppt·pptx를 읽을 수 없음(손상·암호화·확장자와 다른 형식·슬라이드 없음, DEV-475) — `code=SOURCE_CONVERSION_FAILED`, `fileName` 포함. 파일을 교체해 다시 올린다 |
| 400 | ppt·pptx 변환 PDF가 한도 초과 — `code=SOURCE_SIZE_EXCEEDED`, `actual`은 변환된 PDF 바이트(원본이 아님) |
| 400 | 토큰 측정 중 문서를 읽을 수 없음(손상·암호화 PDF, 잘못된 인코딩 텍스트 등) — `code=SOURCE_PARSE_FAILED`, `fileId`·`fileName` 포함. 파일을 교체해 다시 올린다 |
| 502 | 원본 읽기 또는 변환 PDF 저장 실패 — `code=STORAGE_FAILED` |
| 502 | 토큰 계산 provider 호출 실패 — `code=TOKEN_COUNT_FAILED`(`failureType=PROVIDER_FAILURE`). 파일 문제가 아니므로 재시도 안내 |

> **토큰 측정(DEV-645)**: 저장한 파일(ppt·pptx는 변환 PDF)의 LLM 입력 토큰을 이 시점에 재어 저장하고 `credits` 로 응답한다. 측정에 실패하면 업로드도 실패한다 — 토큰이 없는 파일은 퀴즈 생성에서 과금할 수 없기 때문이다. 측정 때문에 응답이 수 초 느려질 수 있다.

> 0바이트·한도 초과로 거부된 S3 객체는 서버가 **즉시 삭제**한다(고아 객체 방지). 단 ppt·pptx의 변환 실패·변환 PDF 초과 시에는 **원본 객체를 남긴다**.

> **ppt·pptx 변환(DEV-475)**: 업로드 완료 시점에 서버가 슬라이드를 한 장씩 그려 **페이지당 이미지 한 장인 PDF**로 저장한다(장변 1280px, JPEG). 응답의 `fileType`은 `PDF`, `url`은 `.pdf` 객체이며 `name`은 원본 파일명(예: `강의.pptx`)을 유지한다. 이후 퀴즈 생성·토큰 계산은 일반 PDF와 같다(페이지당 이미지 토큰 과금). 변환은 동기라 슬라이드 수에 비례해 응답이 느려진다(47장 ≈ 3초).

`FileType` 값 — 지원 파일 형식

| 값 | 확장자 | 저장 형식 |
|---|---|---|
| `MD` | `.md` | 그대로 |
| `PDF` | `.pdf` | 그대로 |
| `TXT` | `.txt` | 그대로(모델에 텍스트 문서로 전달) |
| `DOC` | `.doc` | 그대로(Bedrock이 텍스트로 변환해 전달) |
| `DOCX` | `.docx` | 그대로(Bedrock이 텍스트로 변환해 전달) |
| `PPT` | `.ppt` | **PDF**(슬라이드 렌더링) — 응답 `fileType`은 `PDF` |
| `PPTX` | `.pptx` | **PDF**(슬라이드 렌더링) — 응답 `fileType`은 `PDF` |

---

### 3.4 복습/퀴즈 생성 (Reviews)

#### POST /api/reviews
업로드된 콘텐츠(파일)들을 **폴더 단위로 묶어** 퀴즈 생성 잡을 시작한다. **폴더당 잡 1개**를 만들고 즉시 반환한다(비동기). 한 폴더에 여러 파일을 묶을 수 있다.

> **생성 경로(DEV-422)**: 서버 설정 `app.review.generation.pipeline` 이 `cluster` 면 md·txt 는 청킹→임베딩→클러스터별 생성, pdf·pptx 는 페이지 슬라이스별 생성으로 문서당 최대 **20문항**을 만든다(doc·docx 는 통째 생성). `v4` 면 모든 파일이 통째 1회 생성(최대 20문항). 응답·잡 상태·실패 코드 계약은 두 경로가 같다. cluster 모드의 pdf·pptx 는 5페이지 창(1페이지 겹침)으로 텍스트 변환(기본 Nova Lite)한 텍스트로 클러스터 생성한다. 텍스트 변환 결과는 캐시된다.

> **과금(DEV-645)**: 파일별 크레딧은 업로드(complete·노션 가져오기) 때 재어 저장된 토큰으로 정해진다 — 업로드 응답의 `credits` 와 같다. 이 요청에서는 토큰을 다시 재지 않는다. 같은 파일을 여러 폴더에 넣으면 폴더마다 차감된다.

- 인증: **필요**
- 성공 상태코드: **202 Accepted**

요청 필드

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| folders | object[] | O | 생성할 폴더 목록(폴더당 잡 1개). 빈 배열 불가 |
| folders[].name | string | - | 폴더 이름. 생략하면 자동 명명(아래 규칙 참조). **사용자가 직접 입력한 경우에만 보낼 것** — 보내면 생성 완료 후에도 그 이름이 유지되고 AI 제목(DEV-567)이 적용되지 않는다 |
| folders[].fileIds | string[] | O | 폴더로 묶을 콘텐츠(파일) ID 목록. `Content` 응답의 `fileId` 를 그대로 사용 |
| folders[].sourceType | string | - | 업로드 출처 `"image"` / `"file"`(DEV-571 계측 + DEV-567 명명). 촬영·앨범 이미지를 스캔 PDF로 올렸으면 `"image"`. 생략 시 일반 파일. 노션은 서버가 판정하므로 보낼 필요 없음 |

폴더 이름 규칙 (DEV-293 · DEV-567)

- **자동 명명**(`name` 생략):
  - **이미지**(`sourceType="image"`): `"MM/dd 사진 문제집"`(KST 날짜) — 클라 합성 PDF 파일명이 무의미해 서버가 짓는다(DEV-567).
  - 그 외: 첫 콘텐츠 이름을 기반으로 하고, 파일이 2개 이상이면 `" 외 N개"` 접미사를 붙인다(파일 1개: `첫 콘텐츠명`, N개: `"{첫 콘텐츠명} 외 N-1개"`).
  - **파일 업로드 유래** 콘텐츠는 이름에서 **마지막 확장자를 제거**한다(`note.pdf` → `note`). **노션 유래**는 페이지 제목을 그대로 쓴다.
  - 결과가 빈 문자열이면 기본값 **`"제목 없음"`** 을 쓴다.
- **AI 제목**(DEV-567): **이미지 폴더**(`sourceType="image"` + `name` 생략)는 생성 `SUCCEEDED` 시점에 생성된 퀴즈 내용 기반 AI 제목으로 바뀐다 — `"MM/dd 사진 문제집"`은 생성 중 표시용 임시 이름이다. AI 제목 생성이 실패하면 임시 이름이 그대로 남는다. 파일·노션 유래 자동 명명 이름은 그대로 유지된다(전 소스 확대는 후속).
- 이름이 **255자(UTF-16)** 를 넘으면 **자소(grapheme) 경계에서 절단**한다 — 이모지·결합 문자가 중간에서 깨지지 않는다. 자동 명명의 `" 외 N개"` 접미사는 절단 시에도 보존되고 앞부분이 줄어든다.
- `name` 을 직접 지정한 경우에도 앞뒤 공백 제거(trim)와 255자 절단은 동일하게 적용된다(확장자 제거는 없음).

요청 예시
```json
{
  "folders": [
    { "name": "스프링 노트", "fileIds": ["file-1", "content-1"] },
    { "fileIds": ["file-2"] }
  ]
}
```

응답 필드: `{ jobs: [...] }` (`StartedJobsResponse`)

| 필드 | 타입 | 설명 |
|---|---|---|
| jobs[].folderName | string | 해당 잡이 만들 폴더 이름(자동 명명 포함). 자동 명명 **이미지** 잡은 생성 완료 시 AI 제목으로 바뀌므로 임시 이름으로 취급할 것(DEV-567) |
| jobs[].jobId | string | 생성된 잡 식별자(폴링에 사용) |
| jobs[].status | `QuizGenerationStatus` | 접수 직후 상태(`PENDING`) |

응답 예시 (202)
```json
{
  "jobs": [
    { "folderName": "스프링 노트", "jobId": "job-1", "status": "PENDING" },
    { "folderName": "file-2", "jobId": "job-2", "status": "PENDING" }
  ]
}
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | `folders` 누락 / 폴더의 `fileIds` 가 비어 있음 |
| 403 | 콘텐츠 소유자가 아님 |
| 403 | 크레딧 부족 — `code=INSUFFICIENT_CREDIT`, `balance`(차감 가능한 합계)·`requested` 포함. 구독 크레딧 + 유효기간 없는 크레딧의 **합계**가 요청 파일들의 `credits` 합보다 적을 때만 발생(§3.8) |
| 404 | 콘텐츠를 찾을 수 없음 |
| 409 | 토큰이 저장되지 않은 파일(DEV-645 배포 전 업로드, 또는 노션 가져오기 중 토큰 측정 실패) — `code=LLM_INPUT_TOKENS_MISSING`, `fileId`·`fileName` 포함. 잡 생성·과금 전 거부. 해당 파일을 다시 업로드(노션은 다시 가져오기)하도록 안내 |

---

#### GET /api/reviews/jobs/{jobId}
퀴즈 생성 잡의 진행 상태를 조회한다(폴링용).
- 인증: **필요**
- 성공 상태코드: **200**

경로 파라미터

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| jobId | path | string | O | 잡 식별자 |

응답 필드

| 필드 | 타입 | 설명 |
|---|---|---|
| status | `QuizGenerationStatus` | PENDING / RUNNING / SUCCEEDED / FAILED |
| progress | int | 진행률 0–100. **줄지 않는다.** 파일 처리 중에는 최대 95 이고, 폴더 저장까지 끝난 `SUCCEEDED` 에서만 100(DEV-655). 단계 파이프라인(`staged`)은 처리 단계 기준으로 오른다 — 파일 진행률은 형식과 무관하게 같은 구간 — 읽기 0–45(pdf·ppt·doc·docx 는 준비 5 → 전사 창 단위로 45, md·txt·노션은 원문을 받으면 바로 45) → 청킹 50 → 청크 처리 50–100(개념·생성·필터 스텝 단위). 잡 값은 ⌊95 × 파일 진행률 평균⌋ 이라 **잡 progress 47 미만 = 자료 읽는 중, 47–94 = 문제 생성 중, 95 = 문제집 저장 중**으로 읽을 수 있다(앱 단계 문구용 계약). 다른 경로(v4·cluster)는 파일이 끝날 때만 오른다. 서버는 5%p 이상 오를 때만 저장하므로 폴링 간 값이 한 번에 크게 뛸 수 있다 — 앱은 다음 값까지 보간만 하고 서버 값을 넘겨 표시하지 않는다 |
| folderId | string \| null | 성공 시 생성된 퀴즈 폴더 id, 실패하면 `null`. **큐 경로(DEV-694, 서버 설정 `GENERATION_QUEUE_ENABLED` + `staged`)에서는 `RUNNING` 중에도 값이 있다** — 잡 시작 때 폴더를 먼저 만들고 문항을 묶음마다 붙이므로, 앱은 이 폴더를 바로 열어 지금까지 나온 문항을 풀 수 있다(폴더 목록의 `generating` 이 `true` 인 동안 문항이 늘어난다). 기존 경로는 성공 전 `null` |
| folderName | string \| null | 폴더 이름. **자동 명명 이미지 잡은 `SUCCEEDED` 시점에 생성 내용 기반 AI 제목으로 바뀐다**(DEV-567) — 완료 후에는 시작 응답의 이름 대신 이 값을 쓸 것. 사용자 지정·파일·노션 유래 이름은 그대로 유지 |
| failedFiles | string[] | 생성에 실패한 파일 이름 목록(부분 실패 시 채워짐, 없으면 빈 배열) |
| failedFileDetails | object[] | 실패 파일별 상세 — `{ fileName, failureCode, errorMessage }`(없으면 빈 배열) |
| failureCode | `QuizGenerationFailureCode` \| null | **실패 사유 코드(클라이언트 분기용)** — `EMPTY_CONTENT` / `NOT_QUIZZABLE_SOURCE` / `CONCEPT_EXTRACTION_EMPTY` / `TRANSCRIPTION_EMPTY` / `PDF_PARSE_FAILED` / `PDF_PROCESSING_FAILED` / `SOURCE_UNAVAILABLE` / `AI_ERROR` / `INVALID_CHOICES` / `REGENERATION_EMPTY` / `UNKNOWN`(아래 표). 전 파일이 같은 코드로 실패하면 그 코드, 갈리면 `UNKNOWN`(→ `failedFileDetails` 참조). 성공·진행 중과 V28 이전 실패 잡은 `null`. `errorMessage` 는 표시용 문장이라 분기에 쓰지 말 것 |
| errorMessage | string \| null | 실패 시 에러 메시지, 그 외 `null`. 전 파일이 같은 사유로 실패하면 그 사유가 그대로 담긴다 |

`failureCode` 값 (아래 네 값은 재시도해도 결과가 같다 — 다른 자료 선택 안내. DEV-598에서 `EMPTY_CONTENT` 를 원인별로 나눴다)

| 값 | 의미 |
|---|---|
| `EMPTY_CONTENT` | 원본 입력이 실제로 빔(본문·마크다운·청크 없음) |
| `NOT_QUIZZABLE_SOURCE` | 입력은 있으나 생성 모델이 출제를 거절함(빈 결과·거절 안내만 반환, 긴 문서는 모든 구간이 거절) |
| `CONCEPT_EXTRACTION_EMPTY` | 자료에서 학습할 개념을 하나도 추출하지 못함 |
| `TRANSCRIPTION_EMPTY` | PDF 전사 결과가 모두 빔(손글씨·저화질 스캔 등 글자를 읽을 수 없음) |
| `REGENERATION_EMPTY` | 약점 재생성(DEV-634)에서 새 문항이 하나도 만들어지지 않음 — 폴더는 무손상이고 다시 시도할 수 있다(위 네 값과 달리 재시도 가능) |

응답 예시 — 성공 (200)
```json
{ "status": "SUCCEEDED", "progress": 100, "folderId": "folder-1", "folderName": "스프링 노트", "failedFiles": [], "failedFileDetails": [], "failureCode": null, "errorMessage": null }
```

응답 예시 — 실패 (200)
```json
{ "status": "FAILED", "progress": 50, "folderId": null, "folderName": "스프링 노트", "failedFiles": ["broken.pdf"],
  "failedFileDetails": [ { "fileName": "broken.pdf", "failureCode": "EMPTY_CONTENT", "errorMessage": "원본 자료에 콘텐츠가 없어 문제를 생성할 수 없습니다." } ],
  "failureCode": "EMPTY_CONTENT",
  "errorMessage": "원본 자료에 콘텐츠가 없어 문제를 생성할 수 없습니다." }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 남의 잡 접근 |
| 404 | 존재하지 않는 잡 |

`status` 값 (`QuizGenerationStatus`) — 퀴즈 생성 잡 상태 (위 `POST /api/reviews` 응답도 동일 enum 사용)

| 값 | 의미 |
|---|---|
| `PENDING` | 생성 요청 접수됨(대기) |
| `RUNNING` | 생성 진행 중 |
| `SUCCEEDED` | 생성 완료(결과 `folderId` 존재) |
| `FAILED` | 생성 실패(`errorMessage` 존재) |

---

#### GET /api/reviews/today
모레 0시(KST) 전에 풀어야 하는 복습 카드를 **due 오름차순 평면 리스트**로 반환한다. **연체(지난 due) 카드도 포함**되며, due 오름차순 정렬이므로 연체 카드가 앞에 온다. (DEV-254)
- 인증: **필요**
- 성공 상태코드: **200**

응답 필드: `{ quizzes: [...] }`

| 필드 | 타입 | 설명 |
|---|---|---|
| quizzes[].quizId | string | 퀴즈(복습 카드) ID — 채점(`.../cards/{quizId}/complete`)에 사용 |
| quizzes[].question | string | 문제 |
| quizzes[].answer | string | 정답 |
| quizzes[].dueAt | string(ISO-8601) | 다음 복습 예정 시각(Instant, UTC) |
| quizzes[].sourceName | string \| null | 생성 원본 소스 이름(노션 페이지 제목/파일명, 생성 시점 스냅샷 — DEV-373). 출처 미기록 퀴즈(V18 이전 복수 소스 폴더, 2026-10-28 이전 약점 재생성 세트 — DEV-679 로 수정)는 null |
| quizzes[].sourceType | string \| null | 생성 원본 소스 종류 `NOTION` / `FILE`. 출처 미기록 퀴즈는 null |
| quizzes[].example | boolean | 가입 시 시드된 예시 폴더의 카드 여부(DEV-394). 클라이언트는 **잠금화면 큐에서만 제외**한다(홈·복습·모의고사는 일반과 동일 — DEV-379) |
| quizzes[].choices | string[] | **객관식 보기(생성 시 저장된 `quiz_choices`, 저장 순서 그대로 — DEV-412)**. 정답 위치는 내려주지 않는다 — 클라이언트가 `answer` 문자열을 보기와 대조해 판정한다. 표시 셔플은 클라이언트 몫(quizId 기반 결정적 셔플) |
| quizzes[].gradedCount | int | **누적 정답 횟수**(`review_log` 중 `grade = GOOD` 행 수 — DEV-412·DEV-482). 오답(`AGAIN`)·`HARD`·`EASY` 는 세지 않는다. 클라이언트는 2 미만이면 객관식, 이상이면 회상 카드로 낸다(복습 2단계 전환) — 즉 **2번 맞혀야** 회상형으로 바뀐다 |

응답 예시 (200)
```json
{
  "quizzes": [
    { "quizId": "quiz-1", "question": "FSRS의 R은?", "answer": "Retrievability", "dueAt": "2026-07-23T09:00:00Z", "sourceName": "운영체제 3장", "sourceType": "NOTION", "example": false, "choices": ["Retrievability", "Stability", "Difficulty", "Interval"], "gradedCount": 1 }
  ]
}
```

---

#### GET /api/reviews/practice
**잠금화면 반복 모드(2026-09-22)** 전용 — 복습 주기(due)와 **무관하게** 회원의 활성 복습 카드 전부를 **무작위 순서**로 반환한다. 앱은 이 큐를 순환 출제하며 **풀이를 채점 API 로 보내지 않는다**(FSRS·`review_log`·스트릭·진척도·`gradedCount` 불변 — 모의고사와 같은 FSRS 미반영 경로). 실수로 `complete` 를 보내도 due 미래 카드는 409 로 걸러진다. **연체 카드는 서버가 막지 못하므로, 이 큐의 풀이를 보내지 않는 것은 전적으로 클라이언트 보장이다.**
- 인증: **필요**
- 성공 상태코드: **200**

쿼리 파라미터 없음 — **상한 없음**: 회원의 활성 카드 전부를 돌려준다(응답 크기는 퀴즈 수에 비례).

응답 필드: `{ quizzes: [...] }` (`PracticeReviewResponse` — `GET /api/reviews/today` 와 **동일한 `Quiz` 구조**: quizId·question·answer·dueAt·sourceName·sourceType·example·choices·gradedCount). `dueAt` 은 참고용이다. `gradedCount` 의 의미는 today 와 같지만(서버 `review_log` 의 GOOD 횟수) **단계 판정은 클라이언트 정책**이다 — Android 반복 모드는 이 큐를 **객관식 고정**으로 내고 회상형 전환을 하지 않는다(간격 없는 반복은 "간격을 두고 2번 맞힘"의 근거가 못 되기 때문, 2026-09-23 확정).

대상 필터는 today 와 동일(활성·미삭제 퀴즈, 활성·미삭제 폴더)하되 due 조건만 없다.

응답 예시 (200)
```json
{
  "quizzes": [
    { "quizId": "quiz-7", "question": "FSRS의 S는?", "answer": "Stability", "dueAt": "2026-10-30T09:00:00Z", "sourceName": "운영체제 3장", "sourceType": "NOTION", "example": false, "choices": ["Stability", "Retrievability", "Difficulty", "Interval"], "gradedCount": 2 }
  ]
}
```

---

#### GET /api/reviews/folders/{folderId}/queue
**폴더 큐(DEV-648)** — 폴더 한 곳의 활성 퀴즈 전부를 반환한다. 앱은 응답을 **잠금화면 기본 큐**에 넣는다. 복습 주기(FSRS)·복습 카드(`review_card`)와 무관하며, 카드가 없는 퀴즈도 폴더에 있으면 포함된다.
- 인증: **필요**
- 성공 상태코드: **200**

경로 파라미터

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| folderId | path | string | O | 퀴즈 폴더 ID |

대상·정렬
- 대상: 요청 회원 소유 폴더의 활성·미삭제 퀴즈. **비활성 폴더는 빈 목록**(200)을 준다.
- 정렬: 퀴즈 id 오름차순(변경될 수 있음).
- 상한: 없음 — 폴더 안 퀴즈 수로 자연히 제한된다.

응답 필드: `{ quizzes: [...] }` (`FolderQueueResponse`)

| 필드 | 타입 | 설명 |
|---|---|---|
| quizzes[].quizId | string | 퀴즈 ID |
| quizzes[].question | string | 문제 |
| quizzes[].answer | string | 정답(보기 중 하나의 텍스트) |
| quizzes[].sourceFileId | string \| null | 생성 원본 파일 ID — 회독 순환 큐의 파일 그룹핑 키(DEV-649). 출처 미기록 퀴즈(V18 이전 복수 소스 폴더, 2026-10-28 이전 약점 재생성 세트 — DEV-679 로 수정)면 `null` |
| quizzes[].sourceName | string \| null | 생성 원본 소스 이름. 출처 미기록 퀴즈면 `null` |
| quizzes[].sourceType | `SourceType` \| null | 생성 원본 소스 타입. 출처 미기록 퀴즈면 `null` |
| quizzes[].example | boolean | 예시 폴더의 퀴즈 여부 |
| quizzes[].choices | string[] | 객관식 보기(저장 순서) |
| quizzes[].solvedInCycle | boolean | **이번 회독에 1회 이상 풀었는가** — 폴더 목록 `cycleSolvedCount` 와 같은 창(직전 회독 완료·재생성 이후)·같은 기준(회독 풀이 `attempt` 만, 구채점 제외). 클라는 로컬 회독 진행(기기 메모 — 로그아웃·재설치·기기 교차로 유실)을 이 값과 **합집합**으로 시드해 이어풀기를 복원한다. `true` 인 퀴즈 수 = `cycleSolvedCount` |

`today`·`practice` 응답과 달리 **`dueAt`·`gradedCount` 가 없다** — FSRS 를 쓰지 않고 항상 객관식으로 출제하는 큐이기 때문이다.

응답 예시 (200)
```json
{
  "quizzes": [
    { "quizId": "quiz-1", "question": "FSRS의 S는?", "answer": "Stability", "sourceFileId": "file-1", "sourceName": "운영체제 3장", "sourceType": "NOTION", "example": false, "choices": ["Stability", "Retrievability", "Difficulty", "Interval"], "solvedInCycle": false }
  ]
}
```

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 남의 폴더 |
| 404 | 없거나 삭제된 폴더 |

---

#### GET /api/reviews/cards
선택한 폴더(들)에서 **복습 주기가 도래한(연체 포함)** 카드만 due 오름차순으로 반환한다. 홈의 폴더별 복습 진입에 사용한다. 없는 폴더·남의 폴더·빈 폴더는 조용히 걸러져 빈 목록이 된다.
- 인증: **필요**
- 성공 상태코드: **200**

쿼리 파라미터

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| folderIds | query | string[] | O | 조회할 퀴즈 폴더 ID 목록(쉼표 구분: `?folderIds=folder-1,folder-2`) |

응답 필드: `{ quizzes: [...] }` (`FolderReviewCardsResponse` — `GET /api/reviews/today` 와 동일한 `Quiz` 구조)

| 필드 | 타입 | 설명 |
|---|---|---|
| quizzes[].quizId | string | 퀴즈(복습 카드) ID — 채점(`.../cards/{quizId}/complete`)에 사용 |
| quizzes[].question | string | 문제 |
| quizzes[].answer | string | 정답 |
| quizzes[].dueAt | string(ISO-8601) | 다음 복습 예정 시각(Instant, UTC) |
| quizzes[].sourceName | string \| null | 생성 원본 소스 이름(스냅샷 — DEV-373). 출처 미기록 퀴즈는 null |
| quizzes[].sourceType | string \| null | 생성 원본 소스 종류 `NOTION` / `FILE`. 출처 미기록 퀴즈는 null |
| quizzes[].example | boolean | 예시 폴더의 카드 여부(DEV-394) — `GET /api/reviews/today` 와 동일 |
| quizzes[].choices | string[] | 객관식 보기(DEV-412) — `GET /api/reviews/today` 와 동일 |
| quizzes[].gradedCount | int | 누적 정답 횟수(GOOD 만 — DEV-412·DEV-482) — `GET /api/reviews/today` 와 동일 |

응답 예시 (200)
```json
{
  "quizzes": [
    { "quizId": "quiz-1", "question": "DDD란?", "answer": "도메인 주도 설계", "dueAt": "2026-07-23T09:00:00Z", "sourceName": "스프링 정리.md", "sourceType": "FILE", "example": false, "choices": ["도메인 주도 설계", "데이터 주도 설계", "문서 주도 설계", "디자인 주도 개발"], "gradedCount": 0 }
  ]
}
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | `folderIds` 누락 |

> `GET /api/reviews/today` 는 오늘·내일(연체 포함)의 **전체** 복습 카드를, 이 엔드포인트는 **선택 폴더**의 due 도래(연체 포함) 카드를 준다.

---

#### POST /api/reviews/cards/{quizId}/complete
퀴즈를 `grade`로 채점해 FSRS로 다음 복습일을 갱신하고 복습 로그를 남긴다. **due가 미래인 카드(이미 채점되어 다음 주기를 기다리는 카드)는 409로 거부**한다 — 낡은 클라이언트 큐에서 온 중복 채점이 FSRS 기록을 오염시키지 않게 하기 위함이다. (DEV-253)
- 인증: **필요**
- 성공 상태코드: **204 No Content** (응답 body 없음)

경로/요청 필드

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| quizId | path | string | O | 복습 카드가 붙은 퀴즈 ID(`GET /api/reviews/today` 의 `quizId`) |
| grade | body | `Grade` | O | 회상 성공도 평가(FSRS Rating) |
| selectedChoice | body | string | X | 사용자가 고른 보기 **원문**(DEV-631 리포트용). 모르겠어요·미전송은 생략(null) |
| source | body | `ReviewSource` | X | 풀이가 일어난 곳 — `LOCKSCREEN` 또는 `APP`(DEV-631 리포트용). 미전송은 생략(null) |

요청 예시
```json
{ "grade": "AGAIN", "selectedChoice": "광합성은 미토콘드리아에서 일어난다", "source": "LOCKSCREEN" }
```

> 채점이 커밋되면 서버가 **회독 완료 판정**(DEV-631)을 이어서 돈다 — 회독 시작 이후 폴더의
> (삭제 안 된) 모든 퀴즈가 1회 이상 풀렸으면 `folder_report` 가 완료되고 리포트가 열린다.
> 회독 시작점(`periodStart`)은 **그 회독의 첫 회독 풀이 시각**이다 — 첫 회독은 폴더의 첫 풀이, 이후는 직전 리포트 완료 뒤 첫 풀이(DEV-659).
> 완료 판정이 세는 풀이는 첫 회독은 전부, 이후는 직전 리포트 완료 시각 이후다.
> 판정 실패는 채점 응답(204)을 바꾸지 않으며 다음 채점에서 복구된다.

---

#### POST /api/reviews/cards/{quizId}/attempt
**회독 풀이 기록**(DEV-640) — 리포트의 "같은 퀴즈로 한 번 더 풀기" 등 회독 반복 풀이 경로.
`complete` 와 달리 **FSRS·복습 주기를 건드리지 않고 `review_log` 만 남기므로 due 가 미래인
카드도 허용**한다. 기록 후 회독 완료 판정이 이어서 돈다. 요청 본문은 `complete` 와 동일
(`grade`·`selectedChoice`·`source`).
- 인증: **필요**
- 성공 상태코드: **204 No Content**

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 해당 퀴즈 소유자가 아님 |
| 404 | 퀴즈를 찾을 수 없음 |
| 409 | 비활성 카드, 또는 삭제(soft-delete)된 퀴즈 — 재생성으로 교체된 폴더의 옛 퀴즈 풀이 포함(DEV-634) |

응답: body 없음 (204)

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 해당 복습 카드 소유자가 아님 |
| 404 | 복습 카드를 찾을 수 없음 |
| 409 | 비활성 카드이거나, 삭제(soft-delete)된 퀴즈(재생성으로 교체된 옛 퀴즈 포함 — DEV-634)이거나, 이미 채점되어 다음 주기를 기다리는 카드(due 미래) |

`grade` 값 (`Grade`) — 회상 성공도(FSRS Rating, 사용자가 스스로 매기는 4단계)

| 값 | 의미 |
|---|---|
| `AGAIN` | 실패(다시) |
| `HARD` | 어렵게 회상 |
| `GOOD` | 무난히 회상 |
| `EASY` | 쉽게 회상 |

---

#### GET /api/reviews/summary
홈 화면용 **복습 요약**(DEV-421): 오늘(KST) 복습 완료/전체 카운트, 이번 주(월~일) 일별 수행 여부·풀이 수, 연속 복습 일수를 한 번에 반환한다. 홈 진입마다 폴더 목록과 병렬 호출을 전제로 한다.
- 인증: **필요**
- 성공 상태코드: **200**

응답 필드 (`ReviewSummaryResponse`)

| 필드 | 타입 | 설명 |
|---|---|---|
| today.completed | int | 오늘(KST) 채점 완료한 카드 수(distinct 퀴즈 기준) |
| today.total | int | 오늘 풀어야 할 카드 수 — **오늘 자정(KST) 전 due 카드(연체 포함)와 오늘 채점한 카드의 합집합**. 채점하면 due가 미래로 밀려 due 집합에서 빠지므로, 합집합으로 채점 전 상태를 되살려 센다. 채점은 due가 지난 카드만 가능(409 — DEV-253)하므로 오늘 채점분은 항상 오늘 due였던 카드이고 `completed ≤ total`이 항상 성립한다 |
| week | boolean[7] | 이번 주 **월~일**(KST) 일별 복습 수행 여부 — 그날 채점 1건 이상이면 `true`. 미래 요일은 `false` |
| weekCounts | int[7] | 이번 주 **월~일**(KST) 일별 풀이 수(DEV-665) — 그날의 채점 기록 수. 복습 채점(`complete`)·회독 풀이(`attempt`) 모두 포함, 같은 퀴즈를 다시 풀어도 1회씩 센다. 미래 요일은 `0`. 항상 `week[i] == (weekCounts[i] > 0)` — 홈 "이번 주 복습" 징검다리 돌의 숫자 |
| streakDays | int | 연속 복습 일수 — 오늘 포함 소급, 하루라도 비면 리셋. **오늘 미복습이어도 어제까지의 연속은 유지**한다(오늘이 아직 끝나지 않았으므로). due 0개였던 날의 스트릭 유지는 과거 due를 복원할 수 없어 미지원(일별 스냅샷 도입 시 후속) |

> `GET /api/reviews/today` 는 오프라인 프리페치를 위해 **모레 0시(KST)** 상한으로 내일 카드까지 내려주지만(내일 카드는 표시용일 뿐 due 전엔 채점 불가 — 409), 이 요약의 "오늘"은 문구 그대로 **내일 0시(KST)** 상한이다. 따라서 `today.total`은 today 큐의 카드 수보다 작을 수 있다.

응답 예시 (200)
```json
{
  "today": { "completed": 14, "total": 20 },
  "week": [true, true, false, true, true, false, false],
  "weekCounts": [23, 8, 0, 15, 4, 0, 0],
  "streakDays": 12
}
```

---

#### GET /api/reviews/reports
**회독 완료 리포트 목록**(DEV-631) — 완료된 회독만, 최근 완료 순. `folderId` 를 주면 그 폴더만,
없으면 회원 전체 폴더. 남의 폴더·없는 폴더·삭제된 폴더는 조용히 걸러져 빈 목록이 된다.
`readAt` 이 null 이면 아직 안 읽은 리포트(뱃지용)다. `totalCount`·`correctCount` 는 그 회독의
풀린 퀴즈·정답 수(목록 행 정답률 표기용) — 델타는 클라이언트가 같은 폴더의 연속 회독으로 계산한다.
- 인증: **필요**
- 성공 상태코드: **200**

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| folderId | query | string | X | 폴더 ID — 생략 시 회원 전체 폴더 |

응답 예시 (200)
```json
{
  "reports": [
    {
      "reportId": "r-2", "folderId": "f-1", "folderName": "생명과학 3단원",
      "cycleNo": 2, "periodStart": "2026-10-13T00:00:00Z",
      "completedAt": "2026-10-20T07:00:00Z", "readAt": null,
      "totalCount": 16, "correctCount": 11
    }
  ]
}
```

---

#### GET /api/reviews/reports/{reportId}
**리포트 상세**(DEV-631) — 저장된 payload 없이, 열 때 그 회독 기간의 `review_log`·`quiz`·`topic`·`concept` 를
집계해 반환한다. 처음 열람하면 `read_at` 이 기록된다(이후 열람은 유지).

집계 규칙: 정답 = `GOOD`·`EASY`(현 클라이언트는 객관식 정답→GOOD·오답→AGAIN 바이너리만 전송),
퀴즈를 기간 내 여러 번 풀면 **마지막 풀이**가 정답 여부를 정한다. 삭제 표시 퀴즈 포함, 현재 active 여부 무관,
모의고사 기록 제외(exam 은 `review_log` 를 쓰지 않음). 주제는 **정답률 낮은 순**.

**열람 제한(DEV-671)** — 무료 회원의 리포트는 처음엔 전부 `access=TEASER` 다. 사용자가 잠긴 리포트에서
**"무료로 1회 체험하기"**(`POST /api/reviews/reports/{reportId}/free-trial`, 아래)를 누른 리포트 1개만 그 뒤로 `FULL`.
프리미엄은 전부 `FULL`. (2026-10-23 변경 — 처음엔 "가장 먼저 완주한 리포트 자동 `FULL`" 이었으나 사용자가 고르는 체험으로 바꿨다.)
- 요금제는 **조회할 때마다** 판정한다(받을 당시 요금제를 기록하지 않음) — 프리미엄으로 바꾸면 무료일 때 받은 리포트도
  `FULL`, 해지하면 프리미엄일 때 받은 리포트도 체험한 리포트 외엔 다시 `TEASER`.
- 체험은 **회원당 한 번**이고 기록은 폴더를 지워도 남는다(체험을 다시 얻는 우회 방지). `trialAvailable` 이 true 면
  아직 안 쓴 것 — 앱은 "프리미엄으로 열기" 대신 체험 버튼을 보인다.
- `TEASER` 응답은 화면 상단 재료만 채운다 — 폴더명·회독 번호·기간(`periodStart`·`completedAt`)·`readAt`·
  `totalCount`·`correctCount`(정답률·문제 수)·`previous`(지난 회독 대비). `habit` 은 `null`, `topics`·`quizResults` 는
  빈 배열 — 앱은 그 아래를 견본 화면으로 흐리게 그리고 카드뉴스를 건너뛴다. 열람 시 `readAt` 기록은 `FULL` 과 같다.
- 리포트 목록(`GET /api/reviews/reports`)·회독 완료 푸시는 요금제와 무관하게 그대로다.
- 인증: **필요**
- 성공 상태코드: **200**

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| reportId | path | string | O | 리포트 ID(목록의 `reportId`, 푸시 딥링크의 `reportId`) |

응답 필드 (`FolderReportDetailResponse`)

| 필드 | 타입 | 설명 |
|---|---|---|
| reportId·folderId·folderName·cycleNo | | 리포트 식별·폴더명·회독 번호 |
| periodStart·completedAt·readAt | instant | 회독 기간과 최초 열람 시각. `periodStart` 는 **그 회독의 첫 회독 풀이 시각** — 첫 회독은 폴더의 첫 풀이(폴더 생성·기능 출시 시각이 아님), 이후는 직전 리포트 `completedAt` 뒤 첫 풀이라 회독 사이 쉰 날은 기간에 안 들어간다(DEV-659) |
| access | string | 접근 수준 — `FULL`(프리미엄 또는 무료 체험한 리포트) / `TEASER`(무료 회원의 그 밖의 리포트, `habit`·`topics`·`quizResults` 마스킹). 위 "열람 제한" 참고 |
| trialAvailable | boolean | `TEASER` 이고 무료 1회 체험을 아직 안 썼다. `FULL` 이면 항상 false |
| totalCount·correctCount | int | 기간 내 풀린 퀴즈 수·그중 정답 수(마지막 풀이 기준). `TEASER` 도 보낸다 |
| habit | object? | 습관 지표. `TEASER` 면 null |
| habit.solvedDays·habit.periodDays | int | 회독 기간(KST 날짜) 중 이 폴더를 풀었던 날 수 / 기간 전체 일수 — "9일 중 8일을 풀었어요" |
| habit.days[] | `{date, solvedCount}` | 기간의 모든 KST 날짜(`yyyy-MM-dd`, 오름차순, 안 푼 날은 0)와 그날 회독 풀이 수(재풀이 포함) — 인트로 습관 격자 |
| topics[] | | `TEASER` 면 빈 배열. 주제별 집계(정답률 낮은 순): `topicId`·`title`·`totalCount`·`correctCount`·`prevTotalCount`·`prevCorrectCount`(직전 회독, 첫 회독은 null). V18 이전 퀴즈(주제 없음)는 `topicId`·`title` null 한 묶음 |
| quizResults[] | | `TEASER` 면 빈 배열. 기간 내 풀린 **전체** 퀴즈의 시험지 리뷰 카드 재료(주제 상세 전체/틀린 탭용) — `topicId`·`conceptId`·`name`·`definition`·`quizId`·`question`·`choices[]`(선지 전문)·`answerNumber`(0-based 정답 번호)·`selectedChoice`(내가 고른 보기, 미전송은 null)·`correct`(마지막 풀이 정답 여부)·`evidenceSentence`·`evidencePages`·`sourceName`. 주제 막대와 같은 순서 |
| quizResults[].evidencePages | int[] \| null | **근거 문장이 있는 쪽수(오름차순, DEV-676)** — 저장값(`quiz.evidence_pages`, DEV-628) 그대로. `null` = 쪽 정보 자체가 없는 퀴즈(DEV-628 이전·단계 파이프라인 외 경로), `[]` = 쪽 개념이 없는 자료(md·txt·노션), `[3, 4]` = 3쪽·4쪽. 앱 표시 예: 근거 문장 아래 `3강_프로세스.pdf · 3–4쪽`, 쪽 정보 없으면 파일 이름만, 둘 다 없으면 문장만 |
| quizResults[].sourceName | string \| null | 문항의 **출처 파일 이름**(`quiz.source_name`). 문제집 하나가 여러 파일로 만들어질 수 있어 쪽수와 함께 보낸다. 없으면 null. 맥에서 올린 파일은 한글이 자모 분리(NFD)된 채일 수 있다(새 이름 DEV-674·기존 이름 DEV-675 에서 정리) |
| previous | object | 직전 회독 요약 `{ cycleNo, totalCount, correctCount }` — 히어로 델타 계산용. 첫 회독은 null. `TEASER` 도 보낸다 |
| regenerate | string | **약점 재생성 버튼 상태(DEV-634)** — `UNAVAILABLE` / `PREMIUM` / `FREE_TRIAL` / `LOCKED`. `FULL`·`TEASER` 모두 보낸다. 아래 "regenerate 값" 참고 |
| regenerationJobId | string \| null | 이 리포트 폴더에서 **진행 중(PENDING/RUNNING)** 인 재생성 잡 ID, 없으면 null. 앱은 재진입 시 이 값이 있으면 `GET /api/reviews/jobs/{jobId}` 폴링을 이어간다 |

`regenerate` 값 (`POST /api/reviews/reports/{reportId}/regenerate` 로 약점 맞춤 퀴즈를 다시 만들 수 있는가)

| 값 | 의미 | 앱 동작 |
|---|---|---|
| `UNAVAILABLE` | 최신 리포트가 아니거나, 이미 재생성했거나, 약점 개념이 없음 | 버튼 **숨김**. 결제 유도 아님 |
| `PREMIUM` | 프리미엄 회원이고 재생성 가능 | 버튼 노출 |
| `FREE_TRIAL` | 무료 회원이 이 리포트로 무료 체험 중이고 재생성 체험을 아직 안 씀(계정당 1회 — 체험 기록이 회원당 한 행) | 버튼 노출 |
| `LOCKED` | 재생성은 가능하지만 이 회원은 자격 없음(무료 · 체험 전/소진) | 잠긴 버튼 → 프리미엄 유도 |

응답 예시 (200)
```json
{
  "reportId": "r-2", "folderId": "f-1", "folderName": "생명과학 3단원", "cycleNo": 2,
  "periodStart": "2026-10-13T00:00:00Z", "completedAt": "2026-10-20T07:00:00Z", "readAt": null,
  "access": "FULL", "trialAvailable": false,
  "regenerate": "PREMIUM", "regenerationJobId": null,
  "totalCount": 16, "correctCount": 11,
  "habit": { "solvedDays": 8, "periodDays": 9,
             "days": [{ "date": "2026-10-08", "solvedCount": 20 }, { "date": "2026-10-09", "solvedCount": 0 }] },
  "topics": [
    { "topicId": "t-1", "title": "광합성", "totalCount": 4, "correctCount": 2,
      "prevTotalCount": 4, "prevCorrectCount": 1 }
  ],
  "quizResults": [
    { "topicId": "t-1", "conceptId": "c-7", "name": "명반응", "definition": "빛에너지를 화학에너지로 바꾸는 단계",
      "quizId": "q-3", "question": "명반응이 일어나는 장소는?",
      "choices": ["틸라코이드 막", "스트로마", "미토콘드리아 내막", "세포질"],
      "answerNumber": 0, "selectedChoice": "스트로마", "correct": false,
      "evidenceSentence": "명반응은 틸라코이드 막에서 일어난다.",
      "evidencePages": [3, 4], "sourceName": "3강_광합성.pdf" }
  ],
  "previous": { "cycleNo": 1, "totalCount": 16, "correctCount": 9 }
}
```

응답 예시 (200, `TEASER` — 무료 회원, 체험 전)
```json
{
  "reportId": "r-2", "folderId": "f-1", "folderName": "생명과학 3단원", "cycleNo": 2,
  "periodStart": "2026-10-13T00:00:00Z", "completedAt": "2026-10-20T07:00:00Z", "readAt": null,
  "access": "TEASER", "trialAvailable": true,
  "regenerate": "LOCKED", "regenerationJobId": null,
  "totalCount": 16, "correctCount": 11, "habit": null,
  "topics": [], "quizResults": [],
  "previous": { "cycleNo": 1, "totalCount": 16, "correctCount": 9 }
}
```

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 해당 리포트 소유자가 아님 |
| 404 | 리포트가 없거나 아직 완료되지 않은 회독 |

---

#### `POST /api/reviews/reports/{reportId}/free-trial` — 리포트 무료 1회 체험
무료 회원이 잠긴(`TEASER`) 리포트 하나를 체험으로 연다(DEV-671 후속). 기록 후 그 리포트의 **전체(`FULL`) 상세**를 돌려준다 —
응답은 `GET /api/reviews/reports/{reportId}` 와 같다. 앱은 이어서 카드뉴스부터 보여준다.
- **회원당 한 번.** 같은 리포트로 다시 부르면 그대로 200(재시도 안전), 이미 다른 리포트에 썼으면 409.
- 프리미엄은 기록하지 않고 상세만 돌려준다(체험을 아껴 둔다).
- 요청 본문 없음. 인증: **필요**. 성공 상태코드: **200**

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 해당 리포트 소유자가 아님 |
| 404 | 리포트가 없거나(삭제한 폴더 포함) 아직 완료되지 않은 회독 |
| 409 | `code=REPORT_FREE_TRIAL_USED` — 무료 체험을 이미 다른 리포트에 씀. 앱은 상세를 다시 불러 "프리미엄으로 열기"로 바꾼다 |

---

#### `POST /api/reviews/reports/{reportId}/regenerate` — 약점 맞춤 퀴즈 재생성
**약점 기반 후속 퀴즈 재생성**(DEV-634) — 최신 완료 리포트에서 틀린 개념 위주로 그 폴더의 퀴즈를 **새로 만들어 교체**한다.
폴더를 선점하고 비동기 잡을 시작해 **202** 를 돌려준다. 진행은 기존 `GET /api/reviews/jobs/{jobId}` 로 폴링한다.
- 자격: 프리미엄, 또는 **이 리포트로 무료 체험 중**이면서 재생성 체험(계정당 1회)을 안 쓴 무료 회원. 버튼 노출은 상세의 `regenerate` 값으로 판단.
- **크레딧은 차감하지 않는다.**
- 폴더당 동시에 1건만 — 이미 진행 중이면 409. 성공하면 기존 퀴즈는 soft-delete 되고 새 퀴즈로 교체된다(같은 폴더 ID 유지).
- 새 퀴즈에도 출처(`sourceFileId`·`sourceName`·`sourceType`)가 붙는다(DEV-679) — 개념이 나온 주제의 원본 콘텐츠 기준이라 복수 파일 폴더는 주제마다 제 파일이 붙는다. 이름은 폴더 안 같은 파일의 기존 퀴즈 스냅샷을 잇고, 없으면 콘텐츠 행에서 읽는다(콘텐츠가 지워졌으면 `null`). `topicId` 는 리포트 `topics[].topicId` 와 같다(DEV-680).
- 폴링 응답은 일반 생성 잡과 같다: 성공 시 `folderId` = 대상 폴더. 실패 시 `failureCode` 가 `REGENERATION_EMPTY`(새로 만든 퀴즈가 없음)일 수 있다. 실패하면 폴더 선점은 풀려 다시 시도할 수 있다.
- 요청 본문 없음. 인증: **필요**. 성공 상태코드: **202**

응답 필드 (`RegenerationStartedResponse`)

| 필드 | 타입 | 설명 |
|---|---|---|
| jobId | string | `GET /api/reviews/jobs/{jobId}` 로 폴링할 잡 ID |
| folderId | string | 교체되는 대상 폴더 ID |

응답 예시 (202)
```json
{ "jobId": "j-9", "folderId": "f-1" }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 해당 리포트 소유자가 아님 |
| 403 | `code=PREMIUM_REQUIRED` — 프리미엄도, 이 리포트의 미사용 무료 체험도 아님 |
| 404 | 리포트가 없거나 아직 완료되지 않은 회독 |
| 409 | `code=REPORT_NOT_LATEST` — 최신 리포트가 아님 |
| 409 | `code=REPORT_ALREADY_REGENERATED` — 이 폴더의 이 회독 리포트로 이미 재생성함 |
| 409 | `code=NO_WEAK_CONCEPTS` — 약점 개념이 없음 |
| 409 | `code=REGENERATION_IN_PROGRESS` — 이미 진행 중. `activeJobId` 포함 — 그 잡을 이어서 폴링 |

서버는 `REPORT_NOT_LATEST` → `REPORT_ALREADY_REGENERATED` → `PREMIUM_REQUIRED` → `NO_WEAK_CONCEPTS` → `REGENERATION_IN_PROGRESS` 순으로 검사한다(그래서 약점 개념이 없는 리포트의 무료 회원은 409 가 아니라 403).

---

#### 푸시: 회독 완료 알림 (서버 → 클라이언트)
**회독 완료 푸시**(DEV-632) — 회독이 완료돼 리포트가 열리면 폴더 주인에게 알림을 **리포트당 1회** 보낸다.
API 호출이 아니라 리마인더와 같은 채널(iOS `APNS_ALERT` 토큰, Android `FCM` 토큰)로 오는 푸시 계약이다.
- 수신거부(`PUT /api/push/reminder-setting` `enabled=false`)면 보내지 않는다 — 리마인더와 같은 토글.
- 문구: 제목 `📬 {폴더명(20자 초과 시 말줄임)} {회독 차수}회독 완주!`(예: `3회독 완주!`), 본문 `이번 회독 리포트가 도착했어요. 지금 열어보세요`

| 키 | 값 | 설명 |
|---|---|---|
| type | `report` | 딥링크 라우팅 키(리마인더의 `reminder_review` 등과 같은 위치). 탭하면 **리포트 탭 목록**으로 간다(iOS·AOS) |
| folderId | string | 리포트의 폴더 ID |
| reportId | string | `GET /api/reviews/reports/{reportId}` 로 열 리포트 ID |

- iOS(APNs): `aps.alert` 밖 **최상위 커스텀 키**로 `type`·`folderId`·`reportId`.
- Android(FCM): data-only 메시지의 `data` 에 `type`·`title`·`body`·`folderId`·`reportId` — 클라가 배너를 그린다(DEV-594).

---

#### 푸시: 퀴즈 생성·재생성 완료 알림 (서버 → 클라이언트)
**퀴즈 준비 완료 푸시**(DEV-634) — 퀴즈 생성 잡(`GENERATE`) 또는 약점 재생성 잡(`REGENERATE`)이 **성공**하면 폴더 주인에게 보낸다
(실패 시에는 보내지 않는다). 채널·수신거부 토글은 회독 완료 푸시와 같다(`PUT /api/push/reminder-setting` `enabled=false` 면 미발송).

| 잡 | 제목 | 본문 |
|---|---|---|
| 생성(GENERATE) | `📝 {폴더명} 퀴즈 준비 완료!` | `지금 바로 첫 문제를 풀어보세요` |
| 재생성(REGENERATE) | `🎯 {폴더명} 약점 맞춤 퀴즈 도착!` | `틀렸던 개념 위주로 새로 만들었어요. 한 바퀴 더 돌아볼까요?` |

| 키 | 값 | 설명 |
|---|---|---|
| type | `folder` | 딥링크 라우팅 키. 탭하면 해당 **폴더(퀴즈)** 로 간다 |
| folderId | string | 대상 폴더 ID |
| jobId | string | 완료된 잡 ID |

- iOS(APNs): `aps.alert` 밖 최상위 커스텀 키로 `type`·`folderId`·`jobId`. Android(FCM): data-only 메시지의 `data` 에 `type`·`title`·`body`·`folderId`·`jobId`.

---

### 3.5 퀴즈·폴더 관리 (Quiz Folders)

퀴즈 생성(3.4)이 만든 **폴더와 퀴즈를 관리**한다. 모든 엔드포인트는 인증(Bearer JWT)이 필요하고, 폴더 소유자가 아니면 **403**, 폴더가 없거나 삭제되었으면 **404** 를 반환한다.

> **삭제는 전부 soft-delete** 다(복습 이력 보존). 삭제된 폴더/퀴즈는 이 API들과 오늘의 복습(3.4)에서 즉시 사라지지만 서버에는 행이 남는다. **폴더 비활성화**는 삭제와 달리 되돌릴 수 있으며, 포함된 퀴즈 전체를 복습 대기열에서 제외한다.

#### GET /api/quiz-folders
내 퀴즈 폴더 목록을 **최근 수정순**으로 반환한다. 홈 화면 폴더 표시와 모의고사(3.6) 폴더 선택에 사용한다. (삭제된 폴더 제외)
- 인증: **필요**
- 성공 상태코드: **200**

응답 필드 (`QuizFoldersResponse`)

| 필드 | 타입 | 설명 |
|---|---|---|
| folders[].folderId | string | 폴더 ID |
| folders[].name | string | 폴더 이름 |
| folders[].active | boolean | 활성 여부 |
| folders[].quizCount | int | 폴더 내 퀴즈 수(삭제된 퀴즈 제외) |
| folders[].progress | int | **진척도(0~100, DEV-412)** — `Σ min(max_stability / 7, 1) / quizCount × 100`. "일주일 뒤에도 90% 이상 확률로 기억나는 상태(S ≥ 7)에 도달한 적 있는 퀴즈"의 부분 점수 평균. `max_stability` 는 카드의 역대 최고 stability 라 `AGAIN` 을 받아도 **내려가지 않는다**(단조 증가 — 학습 진도 달성 지표). 미복습 퀴즈는 분자 0, 분모에는 포함. 목표값 7은 서버 상수(`FolderProgress.TARGET_STABILITY_DAYS`) |
| folders[].example | boolean | **가입 시 시드된 예시 폴더 여부(DEV-394)** — 신규 회원 첫 로그인 때 "문득 사용법" 폴더(5문항, 즉시 due 카드 포함)가 자동 생성된다. 삭제·비활성화는 일반 폴더와 동일하고 재로그인·복구 시 재시드되지 않는다. 클라이언트는 이 플래그의 카드를 **잠금화면 큐에서만 제외**한다(DEV-379) |
| folders[].updatedAt | string(ISO-8601) | 마지막 수정 시각 |
| folders[].cycleNo | int | **현재 회독 번호(DEV-682)** — 진행 중 회독이 있으면 그 번호, 없으면 마지막 완료 회독 + 1, 리포트가 없으면 1 |
| folders[].cycleSolvedCount | int | **이번 회독에 푼 서로 다른 퀴즈 수(DEV-682)** — 회독 완료 판정과 같은 창(직전 회독 완료 시각·폴더 재생성 시각 중 늦은 쪽 이후, exclusive)의 회독 풀이(`/attempt`)만 센다. 같은 퀴즈를 여러 번 풀어도 1, 삭제된 퀴즈 제외, 구채점(`/complete`) 제외. `quizCount` 에 도달하면 회독 완료 |
| folders[].lastSolvedAt | string(ISO-8601) \| null | **마지막 풀이 시각(DEV-682)** — 회독 풀이·복습 채점(구채점 포함) 중 가장 최근. 푼 적 없으면 null |
| folders[].generating | boolean | **퀴즈를 만드는 중인 폴더(DEV-694)** — 큐 경로는 생성 잡 시작 때 폴더를 먼저 만들고 문항을 묶음마다 추가한다. `true` 인 동안 `quizCount` 가 늘어나며, 폴더·문항 편집(이름·활성·삭제·문항 추가/수정/삭제)과 **이 폴더로 리그 개설**(`POST /api/leagues` 의 `folder.folderId`, DEV-705)은 **409 `FOLDER_GENERATING`**, 모의고사 출제·약점 재생성에서 빠지고 회독 완료 판정도 미룬다. 문항은 바로 풀 수 있다(복습 대기열 포함). 잡이 끝나면 `false`, 전부 실패하면 폴더가 사라진다 |
| folders[].generationJobId | string \| null | 만드는 중인 잡 ID(DEV-694) — `GET /api/reviews/jobs/{jobId}` 로 진행률을 본다. 만드는 중이 아니면 `null` |

응답 예시 (200)
```json
{
  "folders": [
    { "folderId": "folder-1", "name": "스프링 노트", "active": true, "quizCount": 12, "progress": 42, "example": false, "updatedAt": "2026-07-23T09:00:00Z", "cycleNo": 2, "cycleSolvedCount": 5, "lastSolvedAt": "2026-07-23T08:30:00Z" }
  ]
}
```

---

#### GET /api/quiz-folders/{folderId}
퀴즈 폴더 **하나의 요약**을 반환한다 — 목록 항목과 동일 스키마(folderId·name·active·quizCount·progress·example·updatedAt·cycleNo·cycleSolvedCount·lastSolvedAt). 진척도 집계를 해당 폴더 범위로만 수행해 목록 조회보다 가볍다. 폴더 1개의 이름·진척도만 필요한 화면(폴더 상세·퀴즈 상세·복습 세션)용. (DEV-401)
- 인증: **필요**
- 성공 상태코드: **200**

응답 예시 (200)
```json
{ "folderId": "folder-1", "name": "스프링 노트", "active": true, "quizCount": 12, "progress": 42, "example": false, "updatedAt": "2026-07-23T09:00:00Z", "cycleNo": 2, "cycleSolvedCount": 5, "lastSolvedAt": "2026-07-23T08:30:00Z" }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 본인 소유가 아닌 폴더 |
| 404 | 폴더 없음(삭제 포함) |

#### PATCH /api/quiz-folders/{folderId}
폴더를 **부분 수정**한다 — 포함된 필드만 변경되고, 생략(null)한 필드는 유지된다.
- 인증: **필요**
- 성공 상태코드: **200**

요청 필드 (최소 하나는 포함)

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| name | string | - | 새 폴더 이름. 빈 문자열 불가 |
| active | boolean | - | 활성 여부. **포함된 퀴즈 전체에 전파**되어 복습 대기열 포함/제외가 일괄 처리됨 |

> 생성 중인 폴더(`generating: true`, DEV-694)는 **409** — 본문 `code: "FOLDER_GENERATING"`, `jobId`(진행 중 잡). 생성이 끝난 뒤 다시 시도한다. 폴더 삭제(`DELETE`)·문항 추가/수정/삭제도 같다.

요청 예시
```json
{ "active": false }
```

응답 필드 (`QuizFolderResponse`)

| 필드 | 타입 | 설명 |
|---|---|---|
| folderId | string | 폴더 ID |
| name | string | 폴더 이름 |
| active | boolean | 활성 여부 |
| updatedAt | string(ISO-8601) | 마지막 수정 시각 |

응답 예시 (200)
```json
{ "folderId": "folder-1", "name": "스프링 노트", "active": false, "updatedAt": "2026-07-23T09:00:00Z" }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | `name`·`active` 둘 다 생략 / 빈 폴더 이름 |
| 403 | 남의 폴더 |
| 404 | 존재하지 않거나 삭제된 폴더 |

---

#### DELETE /api/quiz-folders/{folderId}
폴더와 포함된 퀴즈 전체를 삭제한다(soft-delete). 관련 복습 카드는 오늘의 복습 대기열에서 제외된다.
- 인증: **필요**
- 성공 상태코드: **204 No Content** (응답 body 없음)

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 남의 폴더 |
| 404 | 존재하지 않거나 이미 삭제된 폴더 |

---

#### GET /api/quiz-folders/{folderId}/quizzes
폴더 정보와 폴더에 속한 퀴즈 목록을 반환한다. (삭제된 퀴즈는 제외)
- 인증: **필요**
- 성공 상태코드: **200**

응답 필드 (`QuizzesResponse`)

| 필드 | 타입 | 설명 |
|---|---|---|
| folderId | string | 폴더 ID |
| name | string | 폴더 이름 |
| quizzes[].quizId | string | 퀴즈 ID (수정/삭제에 사용) |
| quizzes[].question | string | 질문 |
| quizzes[].answer | string | 정답 (객관식 보기 중 정답과 동일한 텍스트) |
| quizzes[].choices | string[] | 객관식 보기(생성 순서). 정답은 `answer` 와 일치하는 보기. 복습은 `question`+`answer` 주관식 카드로, 모의고사는 이 보기로 객관식 풀이. 보기 없는 퀴즈(수동 추가 등)는 빈 배열 |
| quizzes[].active | boolean | 복습 대상 여부 (폴더 활성/비활성에 따라 일괄 변경됨) |
| quizzes[].updatedAt | string(ISO-8601) | 마지막 수정 시각 |
| quizzes[].lastReviewedAt | string(ISO-8601) \| null | **마지막으로 채점한 시각**. 아직 한 번도 복습하지 않았으면 `null` |
| quizzes[].dueAt | string(ISO-8601) \| null | **다음 복습 예정 시각**(FSRS 계산값). 복습 카드가 없으면 `null` |
| quizzes[].sourceName | string \| null | **생성 원본 소스 이름**(노션 페이지 제목/파일명, 생성 시점 스냅샷 — DEV-373). 출처 미기록 퀴즈(V18 이전 복수 소스 폴더, 2026-10-28 이전 약점 재생성 세트 — DEV-679 로 수정)는 `null` |
| quizzes[].sourceType | string \| null | 생성 원본 소스 종류 `NOTION` / `FILE`. 출처 미기록 퀴즈는 `null` |
| quizzes[].topicId | string \| null | **이 퀴즈가 나온 주제 ID**(DEV-680) — 리포트 상세 `topics[].topicId` 와 같은 값이라 재생성 완료 확인창의 "어느 주제에서 몇 문항" 집계 키로 쓴다. 주제 없는 퀴즈(V18 이전·수동 추가)는 `null` |

> `lastReviewedAt`·`dueAt` 은 복습 카드(`review_card`)에서 온다. 퀴즈는 생성·수동 추가 시점에 카드를 함께 받으므로 보통 `dueAt` 은 채워져 있고, `lastReviewedAt` 은 첫 채점 전까지 `null` 이다. 이 두 필드는 `QuizResponse` 를 쓰는 **모든 응답**(목록·단건·추가·수정)에 동일한 의미로 실린다. `sourceName`·`sourceType` 도 마찬가지로 `QuizResponse` 공통 — 폴더 이름과 무관한 **퀴즈별** 출처 스냅샷이라 폴더 개명·재구성에 영향받지 않는다. `topicId` 도 `QuizResponse` 공통이다 — 단건·추가·수정 응답에도 실린다.

응답 예시 (200)
```json
{
  "folderId": "folder-1",
  "name": "스프링 노트",
  "quizzes": [
    { "quizId": "quiz-1", "question": "DDD란?", "answer": "도메인 주도 설계",
      "choices": ["도메인 주도 설계", "데이터 주도 설계", "절차 지향 설계", "관점 지향 설계"],
      "active": true, "updatedAt": "2026-07-23T09:00:00Z",
      "lastReviewedAt": "2026-07-25T09:00:00Z", "dueAt": "2026-07-29T09:00:00Z",
      "sourceName": "스프링 정리.md", "sourceType": "FILE", "topicId": "t-1" }
  ]
}
```

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 남의 폴더 |
| 404 | 존재하지 않거나 삭제된 폴더 |

---

#### GET /api/quiz-folders/{folderId}/quizzes/{quizId}
폴더에 속한 퀴즈 **한 건**을 반환한다. 퀴즈 상세·수정 화면이 폴더 전체 목록을 받지 않아도 되게 하는 용도.
- 인증: **필요**
- 성공 상태코드: **200**

응답: `QuizResponse` — `GET .../quizzes` 의 `quizzes[]` 원소와 동일 구조(`lastReviewedAt`·`dueAt` 포함)

응답 예시 (200)
```json
{ "quizId": "quiz-1", "question": "DDD란?", "answer": "도메인 주도 설계",
  "choices": ["도메인 주도 설계", "데이터 주도 설계", "절차 지향 설계", "관점 지향 설계"],
  "active": true, "updatedAt": "2026-07-23T09:00:00Z",
  "lastReviewedAt": null, "dueAt": "2026-07-29T09:00:00Z",
  "sourceName": "스프링 정리.md", "sourceType": "FILE", "topicId": "t-1" }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 남의 폴더 |
| 404 | 존재하지 않거나 삭제된 폴더·퀴즈 (삭제된 퀴즈는 조회되지 않는다) |

---

#### POST /api/quiz-folders/{folderId}/quizzes
질문/정답을 직접 입력해 폴더에 퀴즈를 추가한다. **추가 즉시 복습 카드가 생성**되어 오늘의 복습 대상이 된다. 비활성 폴더에 추가하면 새 퀴즈도 비활성으로 시작한다.
- 인증: **필요**
- 성공 상태코드: **201 Created**

> ⚠️ **현재 outdated**: 퀴즈는 객관식 보기(필수)를 가져야 한다는 정책(DEV-244)이 적용됐으나, 이 요청 DTO 는 아직 보기(`choices`) 입력을 받지 않는다. 따라서 현재 수동 추가는 항상 **400**(보기 없음)으로 거부된다. 요청에 보기 입력을 추가하는 것은 후속 작업.

요청 필드

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| question | string | O | 질문. 빈 문자열 불가 |
| answer | string | O | 정답. 빈 문자열 불가 |

요청 예시
```json
{ "question": "OOP란?", "answer": "객체 지향 프로그래밍" }
```

응답: 추가된 퀴즈 (`QuizResponse` — `GET .../quizzes` 의 `quizzes[]` 원소와 동일 구조)

응답 예시 (201)
```json
{ "quizId": "quiz-2", "question": "OOP란?", "answer": "객체 지향 프로그래밍", "active": true,
  "updatedAt": "2026-07-23T09:00:00Z", "lastReviewedAt": null, "dueAt": "2026-07-23T09:00:00Z" }
```
> 추가 즉시 복습 카드가 생기므로 `dueAt` 은 추가 시각과 같고, `lastReviewedAt` 은 `null` 이다.

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | 빈 질문/정답, **또는 객관식 보기 없음(현재 항상 해당 — 위 outdated 참조)** |
| 403 | 남의 폴더 |
| 404 | 존재하지 않거나 삭제된 폴더 |

---

#### PATCH /api/quiz-folders/{folderId}/quizzes/{quizId}
퀴즈의 질문/정답을 **부분 수정**한다 — 포함된 필드만 변경되고, 생략(null)한 필드는 유지된다.
- 인증: **필요**
- 성공 상태코드: **200**

요청 필드 (최소 하나는 포함)

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| question | string | - | 수정할 질문. 빈 문자열 불가 |
| answer | string | - | 수정할 정답. 빈 문자열 불가 |

> **정답 수정 시맨틱 (DEV-340)**: `answer` 가 **기존 보기 중 하나와 일치하면 그 보기로 정답을 재지정**하고 보기 목록은 그대로 둔다. **일치하는 보기가 없으면 정답 보기의 내용을 새 텍스트로 교체**한다(번호 유지 — 보기 중복이 생기지 않는다). 앱의 정답 편집 UI 는 자유 텍스트 입력이므로 후자가 일반 경로다. 이미 생성된 모의고사 스냅샷(`exam_question_choices`)에는 소급되지 않는다.

요청 예시
```json
{ "question": "JPA 영속성 컨텍스트란?" }
```

응답: 수정된 퀴즈 (`QuizResponse`)

응답 예시 (200)
```json
{ "quizId": "quiz-1", "question": "JPA 영속성 컨텍스트란?", "answer": "도메인 주도 설계",
  "choices": ["도메인 주도 설계", "데이터 주도 설계", "절차 지향 설계", "관점 지향 설계"],
  "active": true, "updatedAt": "2026-07-23T10:00:00Z",
  "lastReviewedAt": "2026-07-25T09:00:00Z", "dueAt": "2026-07-29T09:00:00Z" }
```
> 질문·정답 수정은 복습 스케줄을 건드리지 않는다 — `lastReviewedAt`·`dueAt` 은 수정 전 값 그대로다.

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | `question`·`answer` 둘 다 생략 / 빈 값 |
| 403 | 남의 폴더 |
| 404 | 폴더 또는 퀴즈를 찾을 수 없음 |

---

#### DELETE /api/quiz-folders/{folderId}/quizzes/{quizId}
퀴즈를 삭제한다(soft-delete). 해당 퀴즈의 복습 카드는 오늘의 복습 대기열에서 제외된다.
- 인증: **필요**
- 성공 상태코드: **204 No Content** (응답 body 없음)

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 남의 폴더 |
| 404 | 폴더 또는 퀴즈를 찾을 수 없음 |

---

### 3.6 시험 (Exam)

복습 콘텐츠 폴더(들)를 묶어 **시험 세션**을 만들고, 문항을 풀며 답안을 제출하고 채점한다. 인증(Bearer JWT) 필요. 응답의 필드명은 모두 record 컴포넌트명 그대로다.

#### POST /api/exams
선택한 폴더(들)의 **퀴즈(삭제 제외, 활성 여부 무관 — DEV-344)**를 스냅샷·셔플해 시험 세션을 생성한다. 활성 토글은 FSRS 복습 큐 제외 용도이고, 모의고사는 사용자가 폴더를 명시적으로 고르므로 비활성 폴더/퀴즈도 출제한다. 각 문항의 보기는 **퀴즈 생성 시점에 저장된 객관식 보기(`quiz_choices`)를 그대로 복사**한다(모의고사에서 재생성하지 않음). 보기가 없는 퀴즈는 출제 대상에서 제외된다(생성 정책상 존재하지 않아야 하는 방어 규칙).
- 인증: **필요**
- 성공 상태코드: **201 Created**

요청 필드

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| folderIds | string[] | O | 시험에 포함할 복습 폴더 ID 목록 |

응답 필드: `ExamSessionResponse`

| 필드 | 타입 | 설명 |
|---|---|---|
| id | string | 시험 세션 ID |
| name | string | 시험 이름(서버가 부여) |
| questions[].id | string | 문항(퀴즈) ID |
| questions[].question | string | 문제 |
| questions[].choices | string[] | 보기 목록 |
| questions[].sourceRef | string | 출처 — 퀴즈의 생성 원본 소스 이름(시험 생성 시점 스냅샷, DEV-373). 출처 미기록 구퀴즈는 당시 폴더명으로 폴백 |
| questions[].selectedChoice | string \| null | 내가 고른 보기 — 미답 문항이면 `null` (풀이 재진입 시 채워짐) |
| questions[].correct | boolean \| null | 정답 여부 — 답한 문항만, 미답이면 `null` |
| questions[].correctChoice | string \| null | 정답 보기 — 답한 문항만 노출, 미답이면 `null`(정답 은닉) |
| answeredCount | int | 현재까지 답한 문항 수 |
| status | `IN_PROGRESS` \| `COMPLETED` | 시험 상태(서버 정본, 2026-08-28 추가) — 완료 여부는 이 값으로 판단하고 문항 답안 유무로 추론하지 않는다 |

응답 예시 (201)
```json
{
  "id": "exam-1",
  "name": "2026-07-23 시험",
  "questions": [
    { "id": "quiz-1", "question": "FSRS의 R은?", "choices": ["Recall", "Retrievability", "Rating"], "sourceRef": "운영체제 3장" }
  ],
  "answeredCount": 0
}
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | 문항이 없어 시험을 만들 수 없음 |

---

#### GET /api/exams
로그인한 회원의 시험 세션 목록(요약)을 반환한다.

> 신규 회원은 가입 시드로 예시 폴더 기반 **"문득 사용법 모의고사"**(5문항, 미응시)가 함께 생성돼 첫 조회부터 1건이 온다(DEV-397). 일반 시험과 동일하게 응시·삭제할 수 있고, 예시 폴더를 지워도 시험은 스냅샷이라 남는다.
- 인증: **필요**
- 성공 상태코드: **200**

응답: `ExamSummaryResponse` 배열

| 필드 | 타입 | 설명 |
|---|---|---|
| id | string | 시험 세션 ID |
| name | string | 시험 이름 |
| folderCount | int | 포함된 폴더 수 |
| lastActivityAt | string(ISO-8601) | 마지막 활동 시각(Instant) |
| answeredCount | int | 답한 문항 수 |
| totalCount | int | 전체 문항 수 |
| status | string | 진행 상태 (`IN_PROGRESS` / `COMPLETED`) |

---

#### GET /api/exams/{id}
시험 세션 상세(문항 포함)를 조회한다.
- 인증: **필요**
- 성공 상태코드: **200**

경로 파라미터: `id`(path, 시험 세션 ID)

응답: `ExamSessionResponse` (위 `POST /api/exams` 와 동일 구조)

주요 에러

| 상태 | 상황 |
|---|---|
| 404 | 존재하지 않는 시험 |

---

#### PATCH /api/exams/{id}/answers
한 문항에 선택지를 기록하고 **즉시 정오·정답을 반환**한다. 한 번 답한 문항은 잠겨 변경 불가. **마지막 문항에 답하면 시험이 자동 완료**되며 `examCompleted=true` 로 표시된다.
- 인증: **필요**
- 성공 상태코드: **200** (응답 body 있음)

경로/요청 필드

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| id | path | string | O | 시험 세션 ID |
| quizId | body | string | O | 답할 문항(퀴즈) ID |
| selectedNumber | body | int | O | 선택한 보기 번호(choices 의 **0-based 인덱스**) |

요청 예시
```json
{ "quizId": "quiz-1", "selectedNumber": 1 }
```

응답 필드: `AnswerFeedbackResponse`

| 필드 | 타입 | 설명 |
|---|---|---|
| quizId | string | 답을 기록한 문항(퀴즈) ID |
| correct | boolean | 정답 여부 |
| correctChoice | string \| null | 정답 보기 텍스트 |
| examCompleted | boolean | 이 제출로 시험이 자동 완료됐는지 — `true` 면 결과 화면으로 전환 |

응답 예시 (200)
```json
{ "quizId": "quiz-1", "correct": true, "correctChoice": "Retrievability", "examCompleted": false }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | 보기에 없는 선택지 또는 `selectedNumber` 누락(null) |
| 404 | 존재하지 않는 시험 / 해당 시험에 없는 문항 |
| 409 | 이미 답한 문항(잠금) 또는 이미 완료된 시험 |

---

#### 시험 완료 — 별도 엔드포인트 없음 (자동)
마지막 문항에 답(`PATCH /api/exams/{id}/answers`)하면 시험이 **자동 완료**되며, 답안 응답의 `examCompleted=true` 로 표시된다. 별도의 완료 호출 엔드포인트는 없다. 완료된 시험의 결과는 아래 `GET /api/exams/{id}/result` 로 조회한다.

**`ExamResultResponse` 구조** (결과 조회 응답)

| 필드 | 타입 | 설명 |
|---|---|---|
| examId | string | 시험 세션 ID |
| name | string | 시험 이름 |
| totalCount | int | 전체 문항 수 |
| answeredCount | int | 답한 문항 수 |
| correctCount | int | 정답 수 |
| incorrectCount | int | 오답 수 |

응답 예시
```json
{ "examId": "exam-1", "name": "2026-07-23 시험", "totalCount": 10, "answeredCount": 10, "correctCount": 7, "incorrectCount": 3 }
```

---

#### GET /api/exams/{id}/result
완료된 시험의 결과를 조회한다.
- 인증: **필요**
- 성공 상태코드: **200**

경로 파라미터: `id`(path, 시험 세션 ID)

응답: `ExamResultResponse` (위 "시험 완료" 절의 `ExamResultResponse` 구조와 동일)

주요 에러

| 상태 | 상황 |
|---|---|
| 404 | 존재하지 않는 시험 |

---

#### GET /api/exams/{id}/review
완료된 시험의 **문항별 상세 복습**을 조회한다(읽기 전용). 각 문항의 내 선택·정오·정답을 함께 준다. 결과 화면의 "자세히 보기"에 사용한다.
- 인증: **필요**
- 성공 상태코드: **200**

경로 파라미터: `id`(path, 시험 세션 ID)

응답 필드: `ExamReviewResponse`

| 필드 | 타입 | 설명 |
|---|---|---|
| examId | string | 시험 세션 ID |
| name | string | 시험 이름 |
| questions[].id | string | 문항(퀴즈) ID |
| questions[].question | string | 문제 |
| questions[].choices | string[] | 보기 목록 |
| questions[].sourceRef | string | 출처 — 퀴즈의 생성 원본 소스 이름(스냅샷, DEV-373). 출처 미기록 구퀴즈는 당시 폴더명 폴백 |
| questions[].selectedChoice | string \| null | 내가 고른 보기 — 미답 문항이면 `null` |
| questions[].correct | boolean \| null | 정답 여부 — 답한 문항만, 미답이면 `null` |
| questions[].correctChoice | string \| null | 정답 보기 — 답한 문항만 노출, 미답이면 `null`(정답 은닉) |

주요 에러

| 상태 | 상황 |
|---|---|
| 404 | 존재하지 않는 시험 |
| 409 | 아직 완료되지 않은 시험 |

---

#### POST /api/exams/{id}/restart
시험을 다시 시작(답안 초기화)하고 새 세션 상태를 반환한다.
- 인증: **필요**
- 성공 상태코드: **200**

경로 파라미터: `id`(path, 시험 세션 ID)

응답: `ExamSessionResponse`

주요 에러

| 상태 | 상황 |
|---|---|
| 404 | 존재하지 않는 시험 |

---

#### DELETE /api/exams/{id}
시험 세션을 삭제한다.
- 인증: **필요**
- 성공 상태코드: **204 No Content** (응답 body 없음)

경로 파라미터: `id`(path, 시험 세션 ID)

응답: body 없음 (204)

주요 에러

| 상태 | 상황 |
|---|---|
| 404 | 존재하지 않는 시험 |

---

### 3.7 회원 (Members)

로그인한 회원 본인의 온보딩 완료 여부·약관 동의 상태·탈퇴/복구를 다룬다. 대상은 항상 **토큰의 회원 본인**(`me`)이다. (구 `GET/PATCH /api/members/me/settings` 와 `member_setting` 테이블은 2026-09-02 제거 — 잠금화면 토글의 정본이 기기 로컬로 옮겨간 뒤 아무도 읽지 않았다. V3 마이그레이션.)

#### GET /api/members/me/onboarding
내 계정의 **온보딩 완료 여부**를 조회한다. 완료 여부는 기기가 아닌 **계정 단위**로 저장되며, 로그인 응답의 `onboardCompleted` 필드(→ `POST /api/auth/google`)와 같은 값이다.
- 인증: **필요**
- 성공 상태코드: **200**

응답 필드: `OnboardingStatusResponse`

| 필드 | 타입 | 설명 |
|---|---|---|
| onboardCompleted | boolean | 온보딩 완료 여부 |

응답 예시 (200)
```json
{ "onboardCompleted": false }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 404 | 토큰이 가리키는 회원이 존재하지 않음 |

---

#### POST /api/members/me/onboarding/complete
내 계정의 온보딩을 **완료 상태로 전환**한다(요청 바디 없음). 클라이언트가 온보딩 마지막 단계에서 호출하며, **일방향 전이**로 되돌리는 API는 없다. 이미 완료된 계정이 다시 호출해도 같은 200 응답을 반환한다(**멱등** — 재시도·기기 교체에 안전).
- 인증: **필요**
- 성공 상태코드: **200**

응답: `OnboardingStatusResponse` (위와 동일 구조)

응답 예시 (200)
```json
{ "onboardCompleted": true }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 404 | 토큰이 가리키는 회원이 존재하지 않음 |

---

#### GET /api/members/me/terms
내 계정의 **약관 동의 상태**를 조회한다. `termsAgreed`는 저장된 동의 버전과 **서버의 현재 약관 버전이 완전 일치**할 때만 `true`다(구버전에만 동의한 계정은 `false` — 약관 개정 시 자동으로 재동의 대상이 된다). 로그인 응답의 `termsAgreed` 필드(→ `POST /api/auth/google`)와 같은 값이며, 재로그인 없이 오래 유지되는 세션을 위해 **앱 시작 시 호출을 권장**한다.
- 인증: **필요** (약관 미동의 상태에서도 호출 가능 — 전역 차단 예외 경로)
- 성공 상태코드: **200**

응답 필드: `TermsStatusResponse`

| 필드 | 타입 | 설명 |
|---|---|---|
| termsAgreed | boolean | 현재 버전 약관 동의 여부 |
| currentVersion | string | 현재 약관 버전(약관 시행일, 예: `2026-08-05`). 동의 요청 시 이 값을 그대로 `termsVersion`으로 보낸다 |

응답 예시 (200)
```json
{ "termsAgreed": false, "currentVersion": "2026-08-05" }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 404 | 토큰이 가리키는 회원이 존재하지 않음 |

---

#### POST /api/members/me/terms/agree
내 계정의 **약관 동의를 기록**한다. 클라이언트는 사용자가 실제로 본 약관의 버전을 `termsVersion`으로 보내야 하며, **서버가 내려준 `currentVersion`을 그대로 에코**한다(클라이언트에 버전 하드코딩 금지). 서버 현재 버전과 다르면 409를 반환한다 — 구버전 앱이 보지 않은 신판 약관에 동의 처리되는 것을 막는 계약이다. 같은 버전 재요청은 **멱등**이며 최초 동의 시각을 보존한다.
- 인증: **필요** (약관 미동의 상태에서도 호출 가능 — 전역 차단 예외 경로)
- 성공 상태코드: **200**

요청 필드: `AgreeTermsRequest`

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| termsVersion | string | O | 사용자가 본 약관 버전(`GET /api/members/me/terms`의 `currentVersion` 값) |

요청 예시
```json
{ "termsVersion": "2026-08-05" }
```

응답: `TermsStatusResponse` (위와 동일 구조)

응답 예시 (200)
```json
{ "termsAgreed": true, "currentVersion": "2026-08-05" }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | `termsVersion` 누락·공백 |
| 404 | 토큰이 가리키는 회원이 존재하지 않음 |
| 409 | 약관 버전 불일치 — `{"code":"TERMS_VERSION_MISMATCH","currentVersion":"..."}`. 클라이언트는 `currentVersion`으로 최신 약관을 다시 표시한 뒤 재요청한다 |

---

#### DELETE /api/members/me
회원을 **탈퇴(소프트 삭제)** 처리한다. 모든 refresh token이 즉시 무효화되며, **30일 유예 후 영구 삭제**된다. 애플 로그인 회원은 보관해 둔 refresh token으로 Sign in with Apple 연결도 즉시 해제(revoke)한다 — 유예 중 복구하면 애플 로그인만 재인증하면 된다.
- 인증: **필요** (약관 미동의 상태에서도 호출 가능 — 전역 차단 예외 경로)
- 성공 상태코드: **204 No Content** (응답 body 없음)

탈퇴 후 잔여 액세스 토큰으로 일반 API에 접근하면 `401` + `{"code":"MEMBER_WITHDRAWN"}` 이 반환된다(§2 전역 차단). 유예 기간 중 재로그인하면 로그인 응답의 `deleted=true` 로 탈퇴 상태를 알 수 있고, 복구(`PATCH /api/members/me/restore`)로 되돌릴 수 있다.

주요 에러

| 상태 | 상황 |
|---|---|
| 401 | 미인증 또는 이미 탈퇴한 회원 |
| 404 | 토큰이 가리키는 회원이 존재하지 않음 |

---

#### PATCH /api/members/me/restore
**유예 기간(30일) 내의 탈퇴 회원**을 복구한다(요청 바디 없음). 탈퇴 상태가 해제되어 즉시 정상 이용이 가능해진다.
- 인증: **필요** (탈퇴 회원의 전역 401 차단에서 **예외인 경로** — 잔여/재로그인 액세스 토큰으로 호출)
- 성공 상태코드: **204 No Content** (응답 body 없음)

주요 에러

| 상태 | 상황 |
|---|---|
| 401 | 미인증 |
| 404 | 토큰이 가리키는 회원이 존재하지 않음 |
| 409 | 탈퇴 상태가 아닌 회원의 복구 요청 — `{"code":"MEMBER_NOT_WITHDRAWN"}` |
| 409 | 유예 기간(30일) 경과 — `{"code":"RESTORE_GRACE_PERIOD_EXPIRED"}`. 복구 불가, 신규 가입으로 안내한다 |

---

### 3.8 구독·크레딧 (Billing·Credits)

퀴즈 생성의 과금 재화를 조회한다. 생성은 **파일당 크레딧 1**로 게이트되며 크레딧은 두 버킷으로 나뉜다.

| 버킷 | 지급 | 유효기간 |
|---|---|---|
| `SUBSCRIPTION` (구독 크레딧) | 구독 결제(최초·갱신)마다 10 | **이월 없음** — 다음 결제 시 미사용분 소멸, 구독 만료·환불 시 소멸. 해지(자동 갱신 끄기)해도 기간 말까지 사용 가능 |
| `PURCHASED` (유효기간 없는 크레딧) | 크레딧 팩 구매·가입 보너스·초대 보상 | 없음 |

차감은 **구독 크레딧 먼저**, 부족분은 유효기간 없는 크레딧에서 나간다(한 요청에서 두 버킷을 섞어 쓸 수 있다). **두 버킷의 합계가 부족할 때만** 생성 요청(`POST /api/reviews`)이 `403` + `{"code":"INSUFFICIENT_CREDIT","balance":...,"requested":...}` 로 거부된다(`balance` = 차감 가능한 합계). 생성에 실패한 파일분은 차감된 버킷으로 환불된다.

#### GET /api/members/me/entitlement
내 **플랜과 생성 재화 요약**을 조회한다. 사용량/구독 화면 상단 요약용.
- 인증: **필요**
- 성공 상태코드: **200**

응답 필드: `EntitlementResponse`

| 필드 | 타입 | 설명 |
|---|---|---|
| tier | string | `free` \| `premium` |
| credit.subscription | number | 구독 크레딧 잔액(이번 결제 주기분, 이월 없음). 구독한 적 없으면 `0` |
| credit.purchased | number | 유효기간 없는 크레딧 잔액(팩·가입·초대). 팩 환불 회수로 음수가 될 수 있다 |
| credit.total | number | 두 버킷 합계 |
| credit.balance | number | **deprecated** — 종전 의미 그대로 유효기간 없는 크레딧(`credit.purchased` 와 같은 값). 구버전 앱 호환용 |
| monthlyQuota | object \| null | **deprecated** — 구독 크레딧을 종전 월쿼터 게이지 형태로 내려준다. `remaining` = `credit.subscription`, `limit` = 결제 주기당 지급량(10), `used` = `limit - remaining`. **무료 회원은 `null`**. 구버전 앱 호환용 |

> **변경(DEV-518, 비파괴)**: `credit.{subscription, purchased, total}` 추가. 구독 회원의 "이번 달 남은 횟수"는 `credit.subscription` 이다. 출시된 앱이 `credit.balance`·`monthlyQuota` 를 읽고 있어 두 필드는 종전 의미로 유지하며, 클라이언트 전환 후 제거한다.

응답 예시 (200)
```json
{
  "tier": "premium",
  "credit": { "balance": 12, "subscription": 7, "purchased": 12, "total": 19 },
  "monthlyQuota": { "limit": 10, "used": 3, "remaining": 7 }
}
```

---

#### GET /api/members/me/credits
내 **크레딧 잔액과 최근 적립·차감 내역**(최신순 50건, 페이지네이션 없음)을 조회한다.
- 인증: **필요**
- 성공 상태코드: **200**

응답 필드: `CreditHistoryResponse`

| 필드 | 타입 | 설명 |
|---|---|---|
| balance | number | 유효기간 없는 크레딧 잔액(종전 의미 유지). 구독 크레딧을 포함한 버킷별 잔액은 `GET /api/members/me/entitlement` 의 `credit` 을 쓴다 |
| transactions[] | array | 최근 내역(최신순, 최대 50건) |
| transactions[].type | string | `SIGNUP`(가입 보너스) \| `INVITE_INVITEE`(초대 귀속 — 피초대자 보상) \| `INVITE_INVITER`(초대자 보상) \| `GENERATION_SPEND`(퀴즈 생성 차감) \| `GENERATION_REFUND`(생성 실패 환불) \| `PURCHASE`(크레딧 팩 구매) \| `PURCHASE_REVOKE`(환불 회수) \| `SUBSCRIPTION_GRANT`(구독 크레딧 지급) \| `SUBSCRIPTION_EXPIRE`(구독 크레딧 소멸 — 갱신 시 미사용분·만료·환불) |
| transactions[].bucket | string | `SUBSCRIPTION` \| `PURCHASED` — 증감이 일어난 버킷. 한 번의 생성이 두 버킷에서 차감되면 `GENERATION_SPEND` 가 버킷별로 1건씩 내려온다 |
| transactions[].amount | number | 증감량(적립 양수, 차감 음수) |
| transactions[].occurredAt | string | 발생 시각(ISO-8601) |

응답 예시 (200)
```json
{
  "balance": 9,
  "transactions": [
    { "type": "GENERATION_SPEND", "bucket": "PURCHASED", "amount": -2, "occurredAt": "2026-08-30T02:11:00Z" },
    { "type": "GENERATION_SPEND", "bucket": "SUBSCRIPTION", "amount": -3, "occurredAt": "2026-08-30T02:11:00Z" },
    { "type": "INVITE_INVITER", "bucket": "PURCHASED", "amount": 5, "occurredAt": "2026-08-29T11:40:00Z" },
    { "type": "SIGNUP", "bucket": "PURCHASED", "amount": 6, "occurredAt": "2026-08-20T09:00:00Z" }
  ]
}
```

---

### 3.9 친구 초대 (Invites)

초대 코드를 발급·공유하고, 신규 가입자가 코드를 등록(귀속)하면 **양쪽에 크레딧 보상**이 지급된다(피초대자 +5, 초대자 +5 — 초대자 보상은 누적 10회 상한, 금액·상한은 서버 설정값).

#### GET /api/invites/me
내 **초대 코드·공유 링크·초대 성공 수**를 조회한다. 코드가 없으면 이 시점에 발급한다(**멱등** — 재호출해도 같은 코드).
- 인증: **필요**
- 성공 상태코드: **200**

응답 필드: `MyInviteResponse`

| 필드 | 타입 | 설명 |
|---|---|---|
| code | string | 내 초대 코드 |
| shareUrl | string | 공유 링크 — 랜딩 홈 고정(`app.invite.landing-url`, 기본 `https://moondeuk.kr`). 코드는 포함되지 않으므로 앱이 공유 문구에 `code` 를 함께 싣는다 |
| invitedCount | number | 내 코드로 귀속된(초대 성공) 회원 수 |
| invitableUntil | string(ISO-8601) | 초대 참여 마감 시각 — 가입 시각 + 1주일. 클라 남은 시간 표시용 (DEV-480) |
| canInvite | boolean | 현재 초대 참여 가능 여부(서버 시간 기준 판정). `false` 면 클라는 초대 진입점을 숨긴다 (DEV-499) |

응답 예시 (200)
```json
{ "code": "AB12CD", "shareUrl": "https://moondeuk.kr", "invitedCount": 3, "invitableUntil": "2026-09-14T02:00:00Z", "canInvite": true }
```

---

#### POST /api/invites/redeem
**가입 후 1주일 이내**의 회원이 초대 코드를 등록해 초대 관계를 기록하고, 크레딧 보상을 지급한다(피초대자 즉시, 초대자는 상한 내에서). 계정당 1회만 가능하며, 같은 소셜 계정으로 탈퇴·재가입해도 재귀속은 막힌다. 맞초대(서로의 코드를 교차 등록해 보상을 이중 수령)는 차단된다.
- 인증: **필요**
- 성공 상태코드: **201 Created**

요청 필드: `RedeemInviteRequest`

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| code | string | O | 등록할 초대 코드 |

요청 예시
```json
{ "code": "AB12CD" }
```

응답 필드: `RedeemInviteResponse`

| 필드 | 타입 | 설명 |
|---|---|---|
| redeemed | boolean | 귀속 성공 여부(성공 시 항상 `true`) |

응답 예시 (201)
```json
{ "redeemed": true }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | `code` 누락·공백 |
| 403 | 가입 1주일 초과 — `{"code":"REDEEM_WINDOW_EXPIRED"}` |
| 404 | 존재하지 않는 코드(초대자가 탈퇴한 코드 포함) — `{"code":"INVITE_CODE_NOT_FOUND"}` |
| 409 | 자기 자신의 코드 — `{"code":"SELF_INVITE"}` |
| 409 | 이미 귀속된 계정(동일 소셜 계정 재가입 포함) — `{"code":"ALREADY_REDEEMED"}` |
| 409 | 맞초대 — 코드 주인이 이미 내 코드로 귀속된 관계(상호 초대 이중 보상 차단) — `{"code":"MUTUAL_INVITE"}` |

---

### 3.10 리그 (Leagues)

같은 문제집(리그 문제집)을 여러 회원이 리그 기간 동안 풀어 **정답률 → 총 풀이 시간**으로 겨룬다 (DEV-668, **v2 2026-10-26 · v3·v3.1 2026-10-27**). 하루 배정은 없다 — 시작(`startsAt`)과 함께 전체 문제가 열리고 종료(`endsAt`, 배타) 전까지 언제든 이어서 푼다. 운영 리그는 KST 자정 경계(시작일 00:00 ~ 종료일 다음 날 00:00), **사용자 리그는 분 단위 시각**(v3.1 — 예약 시작 또는 바로 시작). 한 문제는 리그당 회원마다 **한 번만** 푼다. 채점은 **서버**가 하며 복습 주기(FSRS)·`review_log`·리포트는 건드리지 않는다.

**리그 종류 (v3)**: **운영 리그**(`official=true`, 관리자 API 로 운영 폴더를 골라 개설 — 앱 "문득 리그") / **사용자 리그**(`official=false`, 회원이 새 자료로 퀴즈를 생성하며 개설 — 앱 "모두의 리그"). 사용자 리그의 참가 방식은 `PUBLIC`(목록 공개) / `CODE`(초대 코드로만 보고 참가). 초대 코드는 대문자·숫자 6자리(0·O·1·I 제외), 사용자 리그(PUBLIC·CODE)마다 발급, 전역 유일 — PUBLIC 리그도 코드로 참가할 수 있다.

**리그 문제집 (v3)**: 사용자 리그 출제용으로 생성된 폴더. 개설자 소유지만 개설자의 문제집 목록·폴더 상세·퀴즈 조회/수정/삭제·복습 큐(오늘의 복습·연습)·잠금화면·시험·리포트 어디에도 나오지 않는다(소유자 API 는 **없는 폴더처럼 404**). 복습 카드도 없다. 리그가 **취소되면 일반 문제집**이 되고 그때 복습 카드가 생긴다(즉시 due). 문제 수 설정·최소 문제 수 없음 — 생성된 활성 문제 전부 출제(운영 리그 개설의 10개 검사는 유지).

**상태 (v3·v3.1)**: `PREPARING`(사용자 리그 생성 중) → 생성 성공 시 시각으로 `UPCOMING`·`RUNNING`·`ENDED`, 생성 실패 시 `CANCELED`. 개설자가 시작 전에 취소해도 `CANCELED`.
- **예약 시작**: 생성 성공 시각이 이미 `startsAt` 이후면 `CANCELED`(폴더는 일반 문제집으로). `PREPARING` 인 채로 `startsAt` 이 지나면 조회 시 `CANCELED` 로 본다.
- **바로 시작(`startNow`, v3.1)**: 생성 성공 시각이 `startsAt` 으로 확정되고 READY → 곧바로 `RUNNING`. 성공 시각이 `endsAt − 1시간` 이후면 `CANCELED`(폴더는 일반 문제집으로). `PREPARING` 인 채로 `endsAt − 1시간` 이 지나면 조회 시 `CANCELED`.

**참가 (v3.1)**: 운영 리그는 시작 전(UPCOMING)에만. **사용자 리그는 PREPARING·UPCOMING·RUNNING** 에 참가할 수 있다(PUBLIC 은 id·코드, CODE 는 코드로만). 늦게 참가해도 남은 기간에 전체 문제를 풀고 정답률 분모는 전체 문제 수 그대로.

> **앱 규칙**: 리그 문항은 **앱의 리그 세션(목록 탭 → 랭킹 → "이어서 풀기")에서만** 푼다. 회독 세션·잠금화면에는 끼워 넣지 않고 내 문제 풀이 제한도 없다. **풀이 시간은 앱이 측정**(문제 표시 → 보기 선택, ms)해 `elapsedMs` 로 보낸다. **문항당 제한 시간은 10초** — 넘기거나 도중에 앱을 나가면 오답이다. 리그 진행도는 서버가 정본이며, 리그 문항을 `attempt`/`complete` 로 보내면 403 이다.

**순위 규칙**: 정답률 내림차순 → 총 풀이 시간 오름차순 → 참가 시각 오름차순. **정답률 = 맞힌 수 ÷ 전체 문제 수**(폴더 활성 문항 수, 안 푼 문제 = 오답). 실시간(하루 경계 없음). `myTopPercent = ceil(rank × 100 / 참가자 수)`(최소 1), 참가자 2명 미만·미참가면 `null`. 정답은 **채점 응답에서만** 내려준다(남은 문제 응답에 `answer` 없음).

공통 에러 코드 (ProblemDetail `code`)

| 상태 | code | 상황 |
|---|---|---|
| 400 | `LEAGUE_INVALID_TITLE` | (v3 개설) 제목이 trim 후 1~200자가 아님 |
| 400 | `LEAGUE_INVALID_PERIOD` | (v3.1 개설, 분 단위로 버린 값으로 검사) 예약 시작: `startsAt` 이 now 이하·now+30일 초과, `endsAt − startsAt` 이 1시간 미만·14일 초과, `startsAt` 누락 / 바로 시작: `endsAt` 이 now+1시간 미만·now+14일 초과 / `endsAt` 누락 |
| 400 | `LEAGUE_INVALID_NICKNAME` | 닉네임이 trim 후 1~30자가 아님 |
| 400 | `LEAGUE_INVALID_ELAPSED` | `elapsedMs` 가 없거나 0 미만 (10000 초과는 거부하지 않고 10000 으로 저장·오답 처리) |
| 403 | `LEAGUE_NOT_PARTICIPANT` | 참가자만 남은 문제 조회·채점·퀴즈 가져가기 가능 |
| 403 | `LEAGUE_NOT_CREATOR` | (v3) 개설자가 아닌 회원의 리그 취소(운영 리그는 회원 API 로 취소 불가) |
| 404 | `LEAGUE_NOT_FOUND` | 리그 없음 · CANCELED 리그를 개설자 아닌 회원이 조회 · CODE 리그에 id 로 참가 |
| 404 | `LEAGUE_INVITE_NOT_FOUND` | (v3) 없는 초대 코드, 또는 CANCELED·ENDED 리그의 코드 |
| 404 | `LEAGUE_QUIZ_NOT_IN_LEAGUE` | 리그 폴더의 활성 문항이 아님(없는 id·삭제·비활성) |
| 409 | `LEAGUE_ALREADY_STARTED` | 이미 시작한 운영 리그·끝난 리그에 참가 시도(사용자 리그는 진행 중 참가 가능) · 시작한 리그 취소 |
| 409 | `LEAGUE_CREATE_LIMIT` | (v3) 내가 연 리그 중 PREPARING·UPCOMING·RUNNING 이 이미 3개(`limit` 속성) |
| 409 | `LEAGUE_NOT_ENDED` | (v3) 끝나지 않은 리그에서 퀴즈 가져가기 |
| 409 | `LEAGUE_IMPORT_EXPIRED` | (v3) 종료 후 30일이 지난 리그에서 퀴즈 가져가기 |
| 409 | `LEAGUE_ALREADY_JOINED` | 이미 참가 |
| 409 | `LEAGUE_NICKNAME_TAKEN` | 리그 내 닉네임 중복(대소문자 무시) |
| 409 | `LEAGUE_NOT_RUNNING` | 진행 중이 아닌 리그에 채점 |
| 409 | `LEAGUE_QUIZ_ALREADY_ANSWERED` | 같은 문항 재풀이 |
| 409 | `LEAGUE_CREATOR_CANNOT_LEAVE` | 개설자가 리그 나가기 시도(시작 전엔 리그 취소) |
| 409 | `LEAGUE_ALREADY_ENDED` | 종료된 리그에서 나가기 |
| 409 | `LEAGUE_ALREADY_SOLVED` | 한 문제라도 푼 참가자가 나가기 |

#### GET /api/leagues
노출 규칙(v3)에 맞는 리그 목록, 시작 오름차순.
- 운영 리그: UPCOMING·RUNNING 전부 + 내가 참가한 ENDED(종료 후 30일 안).
- 사용자 PUBLIC: UPCOMING·RUNNING 전부 · 내가 연 PREPARING · 내가 참가한 ENDED(30일).
- 사용자 CODE: 내가 참가했거나 연 것만(PREPARING·UPCOMING·RUNNING, ENDED 30일).
- CANCELED: 목록에서 제외.
- 인증: **필요** · 성공: **200**

응답 `{ "leagues": [LeagueItem] }`

| 필드 | 타입 | 설명 |
|---|---|---|
| leagueId | string | 리그 ID |
| title | string | 제목 |
| status | `PREPARING`·`UPCOMING`·`RUNNING`·`ENDED`·`CANCELED` | 상태(파생). 목록에는 CANCELED 가 없다 |
| startsAt / endsAt | string(ISO-8601) | 시작 / 종료(배타). 운영 리그는 KST 자정, 사용자 리그는 분 단위(바로 시작은 생성 성공 시각, 초 단위). **바로 시작 리그가 PREPARING(또는 시작 전 취소)이면 `startsAt` = null** |
| startNow | boolean | (v3.1) 바로 시작으로 만든 리그 — 앱은 PREPARING 동안 "바로 시작"으로 표시 |
| previewNicknames | string[] | 순위 위에서부터 참가자 닉네임 최대 3개(목록 카드 아바타 묶음). 참가자가 없으면 `[]`. 나머지 인원은 `participantCount − 길이` |
| totalQuizzes | number | 폴더 전체 문제 수(순위 분모). PREPARING 이면 0 |
| participantCount | number | 참가자 수(탈퇴 회원 제외) |
| joined | boolean | 내 참가 여부 |
| joinable | boolean | 참가 가능 상태이고 **미참가**일 때 `true` — 운영 리그는 시작 전(UPCOMING), 사용자 리그는 PREPARING·UPCOMING·**RUNNING**(v3.1) |
| myNickname | string\|null | 내 리그 닉네임(미참가 null) |
| solvedCount | number | 이 리그에서 내가 푼 수(미참가 0) — 앱 카드 "`solvedCount / totalQuizzes` 문제" 진행 바 |
| correctCount | number | 내가 맞힌 수(미참가 0) |
| totalElapsedMs | number(long) | 내 총 풀이 시간(ms, 문항당 10000 상한 합. 미참가 0) |
| myAccuracy | number\|null | `joined` 면 `correctCount / totalQuizzes`(0~1, 기록 없으면 0.0), 미참가 null |
| myTopPercent | number\|null | `ceil(rank × 100 / participantCount)`(최소 1). 미참가·참가자 2명 미만이면 null |
| official | boolean | (v3) 운영 리그 여부 — 앱 "문득 리그"(true) / "모두의 리그"(false) 구분 |
| joinMode | `PUBLIC`·`CODE` | (v3) 참가 방식. 운영 리그는 항상 PUBLIC |
| creatorNickname | string\|null | (v3) 사용자 리그 개설자의 리그 닉네임("{닉네임}님이 연 리그"). 운영 리그 null |
| isCreator | boolean | (v3) 내가 연 사용자 리그 |
| inviteCode | string\|null | (v3) 사용자 리그(PUBLIC·CODE)의 **개설자·참가자에게** 초대 코드(참가 안 한 사람·운영 리그는 null) |
| importable | boolean | (v3) 퀴즈 가져가기 가능 — 참가자 && ENDED && 종료 후 30일 이내. **기존 문제집(`folderId`)으로 연 리그의 개설자는 항상 false**(원본이 내 문제집에 있다) |
| importDeadline | string(ISO-8601)\|null | (v3) `endsAt + 30일` — ENDED 참가자에게만(위 개설자 제외), 그 외 null |
| importedFolderId | string\|null | (v3) 내가 이미 가져갔고 그 폴더가 살아 있으면 폴더 ID |

모든 값은 **실시간**이다(하루 경계 없음). UPCOMING 리그에 참가한 상태면 기록이 없어 `solvedCount 0 · myAccuracy 0.0` 이고 `myTopPercent` 는 전원 동률(참가순)로 계산된다 — 앱은 UPCOMING 에서 정답률·상위 % 를 표시하지 않는다.

#### GET /api/leagues/{leagueId}
위 LeagueItem 필드 + `folderName`(리그 폴더 이름, PREPARING 이면 null), `myRank`(내 RankEntry — 미참가 null, `accuracy` 는 `myAccuracy` 와 같은 값), `winner`(ENDED 에서만 1위, 그 외 null). CANCELED 리그는 **개설자에게만** `status: "CANCELED"` 로 응답하고 그 외 회원에게는 404(순위표도 같다).
- 인증: **필요** · 성공: **200** · 404 `LEAGUE_NOT_FOUND`

#### POST /api/leagues (v3 — 사용자 리그 개설)
출제 자료는 두 가지 중 하나다.
- **새로 생성(`folder.fileIds`)**: 개설 = 퀴즈 생성 시작. 평소 생성(`POST /api/reviews`)과 **같은 경로**로 소유 검사·공정 사용·크레딧 차감·정산을 한다(프리미엄 무료). 리그는 `PREPARING` 으로 먼저 생기고, 생성 잡이 성공하면 READY(시각으로 UPCOMING…, 바로 시작은 곧바로 RUNNING), 실패하면 CANCELED(크레딧 환불은 생성 정산이 한다).
- **기존 문제집(`folder.folderId`)**: 내 일반 문제집을 **리그 문제집으로 복사**해 생성·크레딧·대기 없이 **곧바로 READY**(예약 시작이면 UPCOMING, 바로 시작이면 즉시 RUNNING — 요청 시각이 시작 시각). 원본 문제집·복습 기록은 그대로 내 문제집에 남고, 사본은 다른 리그 문제집과 같이 개설자에게도 숨겨진다. 응답에 `jobId` 가 없다.

개설자는 `nickname` 으로 **자동 첫 참가자**(혼자여도 진행).
- 인증: **필요** · 성공: **202 Accepted**(두 경우 모두)

요청
```json
{ "title": "토익 단어 리그", "nickname": "문득이", "joinMode": "CODE",
  "startNow": false, "startsAt": "2026-10-27T12:30:00Z", "endsAt": "2026-10-30T14:00:00Z",
  "folder": { "fileIds": ["<fileId>"], "sourceType": "file" } }
```
바로 시작: `{ ..., "startNow": true, "startsAt": null, "endsAt": "2026-10-30T14:00:00Z", ... }`
- `title`: trim 후 1~200자. 리그 문제집 이름으로도 쓴다.
- `startNow`(boolean, 누락 = false), `startsAt`(ISO-8601 instant, `startNow=false` 면 필수 · `true` 면 무시 — null 권장), `endsAt`(필수). (v3.1 — `startDate`/`endDate` 제거)
- 시각은 **분 단위**(초·밀리초는 서버가 버림). 앱은 15분 단위만 고르게 한다.
- 예약 시작: `now < startsAt ≤ now + 30일`, `1시간 ≤ endsAt − startsAt ≤ 14일`.
- 바로 시작: `now + 1시간 ≤ endsAt ≤ now + 14일`. 생성이 끝난 순간 시작한다(보통 몇 분).
- `joinMode`: `PUBLIC` | `CODE`(알 수 없는 값·누락 400).
- `folder`: `fileIds`(+`sourceType`) 또는 `folderId` **둘 중 하나만**(둘 다·둘 다 없음 400).
  - `fileIds`: `POST /api/reviews` 의 `folders[]` 한 항목과 같은 의미(`name` 은 받지 않고 리그 제목을 쓴다). 문제 수 설정 없음.
  - `folderId`: 내 문제집 id(`GET /api/quiz-folders` 의 것). 삭제된 폴더·리그 문제집은 없는 것으로 본다. **생성 중인 폴더**(`generating: true`, DEV-694)는 409 `FOLDER_GENERATING` — 그 순간의 문항만 복사되고 이후 문항이 사본에 반영되지 않으므로 생성이 끝난 뒤 다시 시도한다(DEV-705). 활성 문항 **1개 이상**. 사본 이름은 리그 제목.

기존 문제집으로: `{ "title": "토익 단어 리그", "nickname": "문득이", "joinMode": "PUBLIC", "startNow": true, "endsAt": "2026-10-30T14:00:00Z", "folder": { "folderId": "<folderId>" } }`

응답 `{ "leagueId": "...", "jobId": "...", "inviteCode": "K7Q2MX" }`(초대 코드는 PUBLIC·CODE 모두 발급) — `jobId` 는 `GET /api/reviews/jobs/{jobId}` 로 진행률을 볼 수 있다(성공 시 `folderId` 는 리그 문제집이라 폴더 API 로는 열 수 없다). 앱은 리그 상세/랭킹을 주기 재조회해 `PREPARING` 이 끝났는지 본다. **`folderId` 로 열면 `jobId` 가 없고**(필드 생략) 리그는 이미 READY 라 폴링이 필요 없다.

에러: 400 `LEAGUE_INVALID_TITLE` · `LEAGUE_INVALID_PERIOD` · `LEAGUE_INVALID_NICKNAME` · `LEAGUE_FOLDER_TOO_SMALL`(`folderId` 활성 문항 0개, `required: 1, actual: 0`) · `folderId`/`fileIds` 둘 다 또는 둘 다 없음 · 생성 요청 검증 오류(기존 — `fileIds` 비어 있음 등) / 403 `INSUFFICIENT_CREDIT`·콘텐츠 소유자 아님(기존) · 남의 문제집(`folderId`) / 404 콘텐츠 없음(기존) · `folderId` 없음·삭제됨·리그 문제집 / 409 `LEAGUE_CREATE_LIMIT`(`limit: 3`) · `FOLDER_GENERATING`(`folderId` 가 생성 중인 폴더, `jobId` 속성 — DEV-705) · `LLM_INPUT_TOKENS_MISSING`(기존) / 429·409 공정 사용(기존 코드). 검증 순서: 제목 → 기간 → 닉네임 → 참가 방식 → 동시 개설 → (`folderId` 면 폴더 404/403/409 생성 중/400 빈 폴더 · `fileIds` 면 생성 경로). 거절되면 리그·잡·차감·사본 모두 없다.

#### DELETE /api/leagues/{leagueId} (v3 — 사용자 리그 취소)
개설자만, 시작 전(`PREPARING`·`UPCOMING`)만(바로 시작 리그는 PREPARING 동안만 — 기존 문제집으로 바로 시작한 리그는 즉시 RUNNING 이라 취소할 수 없다). 리그는 `CANCELED`. 리그 문제집은 **새로 생성한 것이면 내 일반 문제집**으로 옮겨지고 그때 복습 카드가 생기며(생성 중이었으면 생성이 끝날 때 옮겨진다), **기존 문제집을 복사한 것이면 사본을 지운다**(원본은 그대로). 이미 취소된 리그는 204(멱등). 수정 API 는 없다.
- 인증: **필요** · 성공: **204** · 403 `LEAGUE_NOT_CREATOR` · 404 `LEAGUE_NOT_FOUND` · 409 `LEAGUE_ALREADY_STARTED`

#### GET /api/leagues/invites/{code} (v3 — 초대 미리보기)
참가 전 리그 정보 — 응답은 **LeagueItem** 하나(제목·기간·참가자 수·`creatorNickname`·`joinable` 등). 코드는 대소문자 무시. RUNNING 사용자 리그도 미리보기되고 `joinable=true`(v3.1, 미참가 시).
- 인증: **필요** · 성공: **200** · 404 `LEAGUE_INVITE_NOT_FOUND`(없는 코드·CANCELED·ENDED)

#### POST /api/leagues/invites/{code}/join (v3 — 초대 코드로 참가)
요청 `{ "nickname": "친구" }` → **201** `{ "leagueId": "...", "nickname": "친구" }`. 규칙·에러는 id 참가와 같고(400 `LEAGUE_INVALID_NICKNAME` · 409 `LEAGUE_ALREADY_STARTED`/`LEAGUE_ALREADY_JOINED`/`LEAGUE_NICKNAME_TAKEN`), 코드가 없거나 CANCELED·ENDED 면 404 `LEAGUE_INVITE_NOT_FOUND`.

#### POST /api/leagues/{leagueId}/import (v3 — 퀴즈 가져가기)
**참가자(개설자 포함)만**, 리그가 **ENDED** 이고 `endsAt` 후 **30일 이내**. 운영 리그에도 적용. 단 **기존 문제집(`folder.folderId`)으로 연 리그의 개설자는 가져갈 수 없다**(원본 문제집이 이미 내 것 — 409 `LEAGUE_CREATOR_OWNS_ORIGINAL`, `importable=false`). 리그 문제집을 통째로 복사해 **내 일반 문제집**(이름 = 리그 제목)을 만든다 — 질문·보기·정답·근거 문장·근거 쪽·출처 이름/타입, 주제·개념(새 id), **원본 파일**(file 행 새 id + S3 객체를 내 `member/{memberId}/` 프리픽스로 복사), `quiz_folder_source` 도 새 파일로. 복습 카드는 새로 초기화(즉시 due). 리그 풀이 기록·리포트·시험은 복사하지 않는다. 노션 원본은 페이지 연결 없이 마크다운 스냅샷으로 복사된다.
- 멱등: 같은 회원의 두 번째 호출은 처음 만든 폴더 id(`created=false`). 그 폴더를 지웠다면 새로 복사(`created=true`).
- 인증: **필요** · 성공: **200** `{ "folderId": "...", "created": true }`
- 에러(검증 순서): 404 `LEAGUE_NOT_FOUND` → 403 `LEAGUE_NOT_PARTICIPANT` → 409 `LEAGUE_CREATOR_OWNS_ORIGINAL` → 409 `LEAGUE_NOT_ENDED` → 409 `LEAGUE_IMPORT_EXPIRED`

#### POST /api/leagues/{leagueId}/join
운영 리그는 **시작 전에만**, 사용자 리그는 **PREPARING·UPCOMING·RUNNING** 에 참가한다(v3.1). 종료 리그는 409 `LEAGUE_ALREADY_STARTED`. **CODE 리그는 id 로 참가할 수 없다**(404 `LEAGUE_NOT_FOUND` — 초대 코드로만). CANCELED 리그도 404.
- 인증: **필요** · 성공: **201 Created**

요청 `{ "nickname": "문득이" }` (trim 후 1~30자, 리그 내 유일) → 응답 `{ "leagueId": "...", "nickname": "문득이" }`

에러: 400 `LEAGUE_INVALID_NICKNAME` · 404 `LEAGUE_NOT_FOUND` · 409 `LEAGUE_ALREADY_STARTED` / `LEAGUE_ALREADY_JOINED` / `LEAGUE_NICKNAME_TAKEN`

#### POST /api/leagues/{leagueId}/leave (리그 나가기)
시작 전(PREPARING·UPCOMING)·진행 중(RUNNING)에, **한 문제도 안 푼 참가자만** 나간다. 참가 행만 지우므로 참가할 수 있는 상태면(사용자 리그는 진행 중에도, 운영 리그는 시작 전에만) 같은 닉네임으로 다시 참가할 수 있다. **개설자는 나갈 수 없다**(시작 전엔 `DELETE /api/leagues/{leagueId}` 로 취소).
- 인증: **필요** · 성공: **204 No Content** (본문 없음)

에러(검사 순서): 404 `LEAGUE_NOT_FOUND`(없는·CANCELED 리그) → 403 `LEAGUE_NOT_PARTICIPANT` → 409 `LEAGUE_CREATOR_CANNOT_LEAVE` → 409 `LEAGUE_ALREADY_ENDED` → 409 `LEAGUE_ALREADY_SOLVED`

#### GET /api/leagues/{leagueId}/quizzes/remaining
리그 폴더 문항 중 **내가 아직 안 푼 것 전부**를 **폴더 순서**로 준다(정답 없음) + 내 진행. 진행 중(RUNNING)이 아니면 `quizzes` 는 빈 배열(200)이되 진행 수치는 그대로. 앱은 리그 세션에 들어갈 때 1회 받아 연속으로 푼다(기기 사본·백그라운드 동기화 없음). (구 `/assignments/today` 대체)
- 인증: **필요** · 성공: **200** · 403 `LEAGUE_NOT_PARTICIPANT` · 404 `LEAGUE_NOT_FOUND`

응답 필드

| 필드 | 타입 | 설명 |
|---|---|---|
| leagueId / leagueTitle | string | 리그 |
| totalQuizzes | number | 폴더 전체 문제 수 |
| solvedCount / correctCount | number | 내가 푼 수 / 맞힌 수 |
| totalElapsedMs | number(long) | 내 총 풀이 시간(ms) |
| quizzes[] | object | `quizId`, `question`, `choices[]`(저장 순서), `sourceName`, `sourceType` — `FolderQueue` 와 같은 필드명. **`answer` 없음**(정답은 채점 응답에서만 — 응답 가로채기로 정답을 미리 아는 치팅 차단). `dueAt`·`gradedCount`·`sourceFileId` 없음(항상 객관식) |

운영진이 폴더 문항을 삭제·비활성화하면 그 문항은 `quizzes` 와 `totalQuizzes` 에서 빠지고, 그 문항의 기존 풀이 기록도 진행·순위 집계에서 빠진다.

#### POST /api/leagues/{leagueId}/quizzes/{quizId}/answer
리그 문항을 **서버가 채점**해 기록한다(한 문항은 한 번만). 검증 순서: `elapsedMs` 400 → 리그 404 → 참가자 403 → 진행 중 409 → 폴더 문항 404 → 이미 풀이 409.
- 인증: **필요** · 성공: **200**

요청 `{ "selectedChoice": "보기 원문 | null(모르겠어요·시간 초과)", "elapsedMs": 4200 }` (`source` 필드 제거)
→ 응답 `{ "correct": true, "answer": "정답 원문", "solvedCount": 3, "correctCount": 2, "totalElapsedMs": 12400 }`

- `elapsedMs`: 앱이 측정한 풀이 시간(ms, long). **없거나 0 미만이면 400 `LEAGUE_INVALID_ELAPSED`**, **10000 초과는 10000 으로 클램프**해 저장(상수 `LEAGUE_TIME_LIMIT_MS = 10_000`). 응답의 `totalElapsedMs` 는 클램프된 값의 합.
- **제한 시간 10초**: 문항당 10초(`elapsedMs` 10000 이하)까지만 정답으로 인정한다. 넘기면 정답 보기를 골랐어도 `correct: false` 로 기록한다. 앱은 10초가 지나거나 풀이 도중 앱을 나가면(백그라운드 전환) 그 문항을 `selectedChoice: null`, `elapsedMs: 10000` 으로 보내고 다음 문항으로 넘어간다.
- `solvedCount`·`correctCount`·`totalElapsedMs` 는 이번 문항을 포함한 이 리그의 내 진행 — 앱 "정답! 지금까지 N문제 맞힘 · 총 M분 S초" 문구에 쓴다.
- 정답 표시는 **이 응답의 `correct`·`answer`** 로 한다(남은 문제 응답에 정답이 없으므로 전송 후 표시 — 리그 세션은 온라인 전용). `LEAGUE_NOT_RUNNING` 은 세션을 닫고, `LEAGUE_QUIZ_ALREADY_ANSWERED`·`LEAGUE_QUIZ_NOT_IN_LEAGUE` 는 그 문항을 건너뛴다.
- 같은 문항 동시 2건은 하나만 200, 나머지는 409 `LEAGUE_QUIZ_ALREADY_ANSWERED`(이중 기록 없음).

#### GET /api/leagues/{leagueId}/ranking
조회 시 집계(실시간). **정답률 = 맞힌 수 / 전체 문제 수** — 안 푼 문제는 오답. 정렬: 정답률 desc → 총 풀이 시간 asc → 참가순. 종료 후 1위가 `winner`. 참가자가 아니어도 조회 가능(`me` null).
- 인증: **필요** · 성공: **200** · 404 `LEAGUE_NOT_FOUND`

응답 `{ "status": "RUNNING", "totalQuizzes": 30, "participantCount": 12, "winner": RankEntry|null, "me": RankEntry|null, "entries": [RankEntry] }`

`RankEntry = { rank, nickname, accuracy(0~1, 항상 수), correct, solved, total, totalElapsedMs, me }` — `total` 은 `totalQuizzes` 와 같고 `me` 는 요청 회원 본인 여부. `entries` 는 순위순이며 `rank` 는 1부터 순번(동률도 순번).

#### Admin (allowlist, 내부 전용)

| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/api/admin/leagues` `{title, folderId, startDate, endDate}` | 201 `{leagueId}`. **운영 리그**(`official=true`, PUBLIC, 바로 READY). 시작일은 **내일부터**(오늘·과거 400 `LEAGUE_INVALID_PERIOD`), 종료일 < 시작일 400. 폴더 활성 문항 수 < **10** 이면 400 `LEAGUE_FOLDER_TOO_SMALL {required: 10, actual}`, 폴더 없음 404. (`dailyQuota` 제거) |
| GET | `/api/admin/leagues` | 종료 포함 전체(사용자 리그 포함, `status` 에 PREPARING·CANCELED 가능), 최신순 `{leagues:[{leagueId,title,folderId,status,startsAt,endsAt,participantCount}]}` |
| DELETE | `/api/admin/leagues/{id}` | 시작 전만 204(참가자·풀이 기록 함께 삭제). 시작 후 409 `LEAGUE_ALREADY_STARTED`. 없으면 404 |

---

## 4. 참고 · 문서 범위

- 3장의 엔드포인트는 모두 **현재 호출 가능한 실제 구현**이며, 경로·상태코드·필드명은 컨트롤러/DTO(`record`) 정의를 근거로 한다. DTO에 `@JsonProperty` 가 없어 **JSON 필드명 = record 컴포넌트명** 이다.
- 이 문서는 **앱 클라이언트용 API만** 다룬다. 다음 엔드포인트는 범위에서 제외한다: 개발자용 API(`/api/dev/**`) — 워크벤치(`/api/dev/workbench/*`), 개발자 콘솔 설정(`/api/dev/config`), 생성 미리보기 실험 4종(`POST /api/dev/previews/*` — `split`·`pdf-split`·`stacked-generate`·`token-count`). 개발자용 API는 `app.dev-api.enabled=true`(dev 프로파일)에서만 등록되며 운영에서는 404다. RevenueCat 웹훅(`POST /api/webhooks/revenuecat` — 외부 결제 이벤트 수신 전용)도 제외한다.
- 개발자 콘솔(`/workbench`, `src/main/resources/devconsole/` — dev 프로파일/`app.dev-api.enabled=true`에서만 서빙, 운영 404)의 **앱 흐름 탭**은 3장의 실제 API와 정렬되어 있어, 브라우저에서 로그인부터 시험까지 전체 흐름을 같은 오리진에서 직접 호출·검증할 수 있다. 실행·사전 조건·트러블슈팅은 `src/main/resources/devconsole/README.md` 참고.
- Swagger UI(springdoc)는 **dev 프로파일 한정**으로 노출된다(`--spring.profiles.active=dev`, `GET /v3/api-docs`, `/swagger-ui.html`). 문서는 그룹 `app`(앱 API, `/api/dev/**` 제외)과 `dev`(개발자용 API)로 나뉜다(`GET /v3/api-docs/app`, `/v3/api-docs/dev`). 모든 도메인(Exam 포함)이 OpenAPI 주석을 갖추고 있다.

---

## 부록 · 전형적인 사용 순서

**노션 페이지 기반**
1. `POST /api/auth/google` → 토큰쌍 획득
2. `GET /api/connections/notion/authorize-url` → 브라우저로 노션 인가 → 콜백 딥링크에서 `connectionId` 획득
3. (선택) `POST /api/connections/{connectionId}/sync` 로 재수집
4. `GET /api/content/sources/notion/items` 로 수집된 페이지 평탄 목록 조회 (또는 `.../pages/search?query=` 로 검색)
5. `POST /api/content/notion` (`connectionId` + `notionPageId`) → 콘텐츠 `fileId` 획득
6. `POST /api/reviews` (`{ "folders": [{ "name": ..., "fileIds": [...] }] }`) 로 퀴즈 생성 시작 → 폴더별 `jobId` 획득
7. `GET /api/reviews/jobs/{jobId}` 폴링 → `SUCCEEDED` 시 `folderId` 로 결과 접근

**파일 업로드 기반**
1. `POST /api/auth/google` → 토큰쌍 획득
2. `POST /api/content/files/presign` (`fileName` + `contentType` + `fileSize`) → `contentId` + `uploadUrl`
3. `uploadUrl` 로 파일을 **S3에 직접 `PUT`**(동일 `Content-Type` 헤더)
4. `POST /api/content/files/{contentId}/complete` (`fileName`) → 콘텐츠 `fileId` 확정
5. `POST /api/reviews` → `jobId` 획득 → `GET /api/reviews/jobs/{jobId}` 폴링

**퀴즈·폴더 관리**
- `GET /api/quiz-folders` 로 내 폴더 목록 조회(홈 화면·모의고사 폴더 선택) → `GET /api/quiz-folders/{folderId}/quizzes` 로 폴더 내 퀴즈 조회(`GET .../quizzes/{quizId}` 로 단건 조회) → `POST`(수동 추가) / `PATCH`(질문·정답 수정) / `DELETE`(삭제).
- 퀴즈 응답의 `lastReviewedAt`·`dueAt` 으로 "복습 여부 표시"와 "다음 복습 예정일"을 그린다 — 별도 복습 로그 조회 없이 이 두 필드로 충분하다.
- `PATCH /api/quiz-folders/{folderId}` (`{ "name": ... }` / `{ "active": false }`) 로 폴더 이름 수정·활성 토글, `DELETE /api/quiz-folders/{folderId}` 로 폴더 삭제(포함 퀴즈 연쇄).

**복습·시험**
- `GET /api/reviews/today` 로 오늘의 복습 카드 조회 → 각 카드를 `POST /api/reviews/cards/{quizId}/complete` (`{ "grade": ... }`) 로 채점(FSRS 갱신).
- `POST /api/exams` (`folderIds`) 로 시험 생성 → `PATCH /api/exams/{id}/answers` 로 답안 제출(마지막 문항 제출 시 자동 완료) → `GET /api/exams/{id}/result` 로 채점 결과 확인.
