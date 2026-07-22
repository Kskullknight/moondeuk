# moondeuk API 스펙

이 문서는 `moondeuk/api` 백엔드가 **실제로 구현한** REST API를 협업자(프론트/앱) 관점에서 정리한 것입니다.
경로·상태코드·필드명은 모두 컨트롤러와 DTO(`record`) 정의, 통합 테스트를 근거로 작성되었습니다.

---

## 1. 개요

- **Base URL**: 환경별 호스트 (예: `http://localhost:8080`)
- **공통 Content-Type**: `application/json` (요청/응답 모두). 에러는 `application/problem+json`
- **인증**: 자체 발급 JWT를 `Authorization: Bearer <accessToken>` 헤더로 전달
- **도메인 3개**
  - **Auth** (`/api/auth/*`) — 구글 로그인, 토큰 재발급/로그아웃
  - **Connections** (`/api/connections/*`, `/api/content/sources/notion/*`) — 노션 워크스페이스 연동·페이지 조회
  - **Reviews** (`/api/reviews/*`) — 노션 페이지 기반 퀴즈(복습) 비동기 생성·조회

> 노션 페이지·퀴즈 생성은 **비동기 잡(job) 모델**입니다. 생성 요청은 `202 Accepted`로 즉시 `jobId`를 돌려주고, 클라이언트가 `GET /api/reviews/jobs/{jobId}`로 폴링해 완료를 확인합니다.

---

## 2. 인증 (Authentication)

- **방식**: OAuth2 Resource Server + 자체 발급 JWT (RS256, RSA 키쌍)
- **요청 헤더**: 인증이 필요한 모든 엔드포인트에 `Authorization: Bearer <accessToken>`
- **토큰 종류**
  - `accessToken` — JWT. `subject`가 `memberId`. 짧은 만료(TTL, 예: 15분)
  - `refreshToken` — 랜덤 문자열. 서버는 **원문을 저장하지 않고 SHA-256 해시만 저장**하며, 재발급 시 **회전(rotate)** 됩니다(이전 토큰 폐기)
- **로그인 → 사용 → 갱신 → 로그아웃 흐름**
  1. `POST /api/auth/google` 에 구글 `idToken` 전달 → `accessToken` + `refreshToken` 수령
  2. 보호된 API 호출 시 `accessToken`을 Bearer 헤더로 전달
  3. `accessToken` 만료 시 `POST /api/auth/refresh` 로 새 토큰쌍 발급(회전)
  4. `POST /api/auth/logout` 으로 `refreshToken` 폐기
- **인증 불필요(permitAll) 경로**
  - `/api/auth/**` (google, refresh, logout)
  - `/api/connections/notion/callback` (브라우저가 토큰 없이 도착하는 노션 OAuth 리다이렉트)
- 그 외 모든 경로는 유효한 `accessToken` 이 없으면 **Spring Security가 기본 401** 을 반환합니다.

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

응답 예시 (200)
```json
{
  "accessToken": "eyJ...",
  "refreshToken": "b1f3...e9",
  "onboardCompleted": false
}
```

주요 에러

| 상태 | 상황                       |
|------|----------------------------|
| 401  | 위조/유효하지 않은 ID 토큰 |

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

응답 예시 (200)
```json
[
  { "connectionId": "conn-1", "workspaceId": "ws-1", "workspaceName": "내 워크스페이스" }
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
- 성공/실패 모두 **302 Found** 로 앱 딥링크로 리다이렉트한다. 응답 body 없음, 예외도 body로 노출하지 않는다.

쿼리 파라미터

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| code | query | string | - | 노션 authorization code |
| state | query | string | - | authorize-url에서 발급한 state |
| error | query | string | - | 사용자가 거부한 경우 노션이 전달 |

리다이렉트 Location (딥링크 예: `moondeuk://connections/notion?...`)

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
| 404 | 존재하지 않는 커넥션 |
| 409 | 이미 수집 진행 중 / 연결이 해제됨 |

---

#### GET /api/connections/{connectionId}/pages/search
커넥션 내 노션 페이지를 실시간 검색한다(노션 API 직접 호출, 평면 목록).
- 인증: **필요**
- 성공 상태코드: **200**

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
| 409 | 연결이 해제됨(노션 401 → 커넥션 REVOKED 처리) |

---

#### GET /api/content/sources/notion/items
수집(sync)되어 캐시된 노션 페이지 목록을 **2계층 트리(루트 + 자식)** 로 반환한다. (URL은 content 네임스페이스지만 connection 도메인이 구현)
- 인증: **필요**
- 성공 상태코드: **200**

쿼리 파라미터

| 이름 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| connectionId | query | string | - | 생략 가능. 회원의 커넥션이 하나뿐이면 자동 선택 |

응답 필드: `{ status, items }` 봉투

| 필드 | 타입 | 설명 |
|---|---|---|
| status | `SyncStatus` | 수집 상태 (NEVER_SYNCED / IN_PROGRESS / COMPLETED / FAILED) |
| items[].id | string | 루트 페이지의 노션 원본 id |
| items[].title | string | 루트 페이지 제목 |
| items[].children[].id | string | 자식 페이지의 노션 원본 id |
| items[].children[].title | string | 자식 페이지 제목 |

응답 예시 (200)
```json
{
  "status": "COMPLETED",
  "items": [
    {
      "id": "root-1",
      "title": "루트 페이지",
      "children": [
        { "id": "child-1", "title": "자식 페이지" }
      ]
    }
  ]
}
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | 커넥션이 여러 개인데 `connectionId` 를 생략 |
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

### 3.3 복습/퀴즈 생성 (Reviews)

#### POST /api/reviews/notion
선택한 노션 페이지들로 퀴즈 생성 잡을 시작한다. **페이지당 잡 1개**를 만들고 즉시 반환한다(비동기).
- 인증: **필요**
- 성공 상태코드: **202 Accepted**

요청 필드

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| connectionId | string | O | 커넥션 식별자 |
| notionPageIds | string[] | O | 노션 페이지 id 목록. `items`/`search` 응답의 `id` 를 그대로 사용. 빈 배열 불가 |

요청 예시
```json
{ "connectionId": "conn-1", "notionPageIds": ["root-1", "child-1"] }
```

응답 필드: `{ jobs: [...] }`

| 필드 | 타입 | 설명 |
|---|---|---|
| jobs[].notionPageId | string | 요청한 노션 페이지 id |
| jobs[].jobId | string | 생성된 잡 식별자(폴링에 사용) |
| jobs[].status | `QuizGenerationStatus` | 접수 직후 상태(항상 `PENDING`) |

응답 예시 (202)
```json
{
  "jobs": [
    { "notionPageId": "root-1", "jobId": "job-1", "status": "PENDING" },
    { "notionPageId": "child-1", "jobId": "job-2", "status": "PENDING" }
  ]
}
```

주요 에러

| 상태 | 상황 |
|---|---|
| 400 | `notionPageIds` 가 빈 배열 |
| 404 | 캐시에 없는 노션 페이지 id 포함 |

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
| progress | int | 진행률 0–100 |
| folderId | string \| null | 성공 시 생성된 퀴즈 폴더 id, 그 외 `null` |
| errorMessage | string \| null | 실패 시 에러 메시지, 그 외 `null` |

응답 예시 — 성공 (200)
```json
{ "status": "SUCCEEDED", "progress": 100, "folderId": "folder-1", "errorMessage": null }
```

응답 예시 — 실패 (200)
```json
{ "status": "FAILED", "progress": 50, "folderId": null, "errorMessage": "퀴즈 생성에 실패했습니다." }
```

주요 에러

| 상태 | 상황 |
|---|---|
| 403 | 남의 잡 접근 |
| 404 | 존재하지 않는 잡 |

`status` 값 (`QuizGenerationStatus`) — 퀴즈 생성 잡 상태 (위 `POST /api/reviews/notion` 응답도 동일 enum 사용)

| 값 | 의미 |
|---|---|
| `PENDING` | 생성 요청 접수됨(대기) |
| `RUNNING` | 생성 진행 중 |
| `SUCCEEDED` | 생성 완료(결과 `folderId` 존재) |
| `FAILED` | 생성 실패(`errorMessage` 존재) |

---

## 4. 미구현 · 계약 예정 엔드포인트

> ⚠️ **아래 엔드포인트는 E2E 계약(`src/test/resources/e2e/index.html`, `README.md`)에 정의돼 있으나 현재 백엔드에 구현되어 있지 않거나, 3장의 실제 구현과 경로·모델이 다릅니다.** 3장은 지금 호출 가능한 실제 API이고, 이 4장은 앞으로 맞춰갈 목표 계약입니다. 클라이언트 구현 시 **현재는 3장을 사용**하세요.
>
> 노션 페이지 기반 생성은 비동기 모델(`POST /api/reviews/notion`, 3.3)로 확정되었습니다. 과거 계약의 동기 `POST /api/reviews`(201)는 이 모델로 대체되어 제외합니다.

### 파일 기반 흐름 (⚠️ 미구현)
파일 업로드 → 파일 기반 문제 생성. 아직 대응 컨트롤러가 없어 **경로만** 확정 상태로 표기합니다.

| 메서드/경로 | 상태 | 인증 | 계약 상태코드 | 설명 |
|---|---|---|---|---|
| `POST /api/content/files` | ⚠️ 미구현 | 필요 | 201 | `multipart/form-data`(파트 `file`, txt/md/pdf, 10MB)로 파일 업로드 → `fileId` 반환 |
| `POST /api/reviews/file` | ⚠️ 미구현 | 필요 | 201 | `fileId`로 문제 **동기 생성**(노션 연결 불필요) |

### 경로·모델이 다른 항목 (구현됨, 계약과 명칭만 상이)
아래 기능은 **구현되어 있으나** E2E 계약과 경로/메서드/필드명이 다릅니다. 계약을 정본으로 맞출지 여부는 미결정입니다.

| E2E 계약 | 현재 구현 (3장) | 차이 |
|---|---|---|
| `POST /api/connections/notion/init` → `{ url }` | `GET /api/connections/notion/authorize-url` → `{ authorizeUrl }` | 메서드(POST→GET)·응답 필드명(`url`→`authorizeUrl`) |
| `POST /api/content/sources/notion/items/sync?connectionId=` → 202 | `POST /api/connections/{connectionId}/sync` → 202 | connectionId 위치(query→path) |
| `GET /api/content/sources/notion/items/search?query=` | `GET /api/connections/{connectionId}/pages/search?query=` | 검색 경로 |

---

## 부록 · 전형적인 사용 순서

1. `POST /api/auth/google` → 토큰쌍 획득
2. `GET /api/connections/notion/authorize-url` → 브라우저로 노션 인가 → 콜백 딥링크에서 `connectionId` 획득
3. (선택) `POST /api/connections/{connectionId}/sync` 로 재수집
4. `GET /api/content/sources/notion/items` 로 수집된 페이지 트리 조회 (또는 `.../pages/search?query=` 로 검색)
5. `POST /api/reviews/notion` 으로 퀴즈 생성 시작 → 각 `jobId` 획득
6. `GET /api/reviews/jobs/{jobId}` 폴링 → `SUCCEEDED` 시 `folderId` 로 결과 접근
