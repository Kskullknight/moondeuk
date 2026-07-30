# 전체 API 수동 E2E 테스트 페이지

프로젝트의 **모든 REST 엔드포인트**를 브라우저에서 실제 입출력과 함께 확인하는 수동 테스트 도구입니다.
로그인 → 노션 연결 → 페이지 목록/검색 → 콘텐츠 확보(fileId) → 리뷰(퀴즈) 생성 → 오늘의 복습(FSRS)
→ 시험(Exam) 라이프사이클까지 단계별 카드로 이어지며, 전용 카드가 없는 경로는 **만능 요청 콘솔**로
직접 호출합니다. 자동화 테스트가 아니며 테스트 클래스패스에서 사용되지 않습니다.

## 실행

```bash
# 1. API 서버 기동 (localhost:8080)
docker compose up --build

# 2. 테스트 페이지 서버 기동 (localhost:8765)
python3 src/test/resources/e2e/server.py

# 3. 브라우저에서 열기
open http://localhost:8765
```

## 구조

- `server.py` — index.html 서빙 + `/auth/*`, `/api/*`를 `localhost:8080`으로 중계하는
  같은 오리진 프록시. 브라우저 CORS를 우회하기 위한 것으로, API 서버에는 CORS 설정이 없다.
  경로 프리픽스(`/api/`·`/auth/`) 기준의 블랭킷 프록시라 새 엔드포인트도 별도 설정 없이 통과한다.
- `index.html` — 단계별 카드 + 만능 콘솔 + 로그. 모든 HTTP 호출은 단일 `call()` 헬퍼를 거치며
  (상대경로 → 프록시, 로그인 시 `Authorization: Bearer` 자동 주입), 요청/응답 원문이 하단 로그에 쌓인다.

### 커버하는 엔드포인트 (도메인별)

- **① Google 로그인** — `POST /api/auth/google` · `POST /api/auth/refresh` · `POST /api/auth/logout`
- **② 노션 연결** — `GET /api/connections` · `GET …/notion/authorize-url` (인가 → 자동 감지 폴링, ADR 0011)
- **③ 페이지 목록·검색** — `POST /api/connections/{id}/sync`(202, 백그라운드 캐시 교체 ADR 0010)
  · `GET /api/content/sources/notion/items?page=&size=`(`{status, items, page, size, totalElements, hasNext}` 봉투;
  계층 없는 평탄 목록 — 휴지통 제외 전 페이지, 제목 순 정렬, 기본 size 100·최대 200; IN_PROGRESS면 재조회)
  · `GET /api/connections/{id}/pages/search?query=`(매칭 페이지 평면 목록, items와 같은 포함 범위)
- **④ 콘텐츠 확보(→ fileId)** — `POST /api/content/notion`(노션 페이지 → 콘텐츠)
  · `POST /api/content/files/presign` → **S3 직접 PUT** → `POST /api/content/files/{contentId}/complete`
- **⑤ 리뷰(퀴즈) 생성** — `POST /api/reviews`(`folders[{name?, fileIds}]`, 202 — 폴더당 잡 1개) → `GET /api/reviews/jobs/{jobId}` 폴링(folderId 산출)
- **⑥ 오늘의 복습(FSRS)** — `GET /api/reviews/today` · `POST /api/reviews/cards/{quizId}/complete`(grade, 204)
- **⑦ 시험(Exam)** — `POST /api/exams`(folderIds) · `GET /api/exams` · `GET /api/exams/{id}`
  · `PATCH /api/exams/{id}/answers`(204) · `POST …/complete` · `GET …/result` · `POST …/restart` · `DELETE …`(204)
- **만능 요청 콘솔** — method/path/body를 직접 입력해 임의 경로 호출. 전용 UI가 없는 경로
  (예: `GET /api/connections/notion/callback`은 302 리다이렉트라 브라우저 전용)나 에러 계약(404 등) 확인에 사용.

## 전제 조건

- 포트 **8765** 고정 — GCP OAuth 클라이언트의 승인된 자바스크립트 오리진에
  `http://localhost:8765`가 등록되어 있어야 Google 로그인 버튼이 동작한다.
- `index.html`의 `CLIENT_IDS`는 `.env`의 `GOOGLE_CLIENT_IDS`와 일치해야 한다.
- **④ 파일 업로드의 S3 직접 PUT은 프록시를 거치지 않는다.** presign이 돌려준 S3 URL로 브라우저가
  직접 PUT하므로, 로컬에서 성공하려면 **S3 버킷 CORS가 `PUT`·오리진 `http://localhost:8765`를 허용**해야 한다.
  (배포 환경도 동일 — 미허용 시 PUT이 CORS로 실패하고 배지·로그에 그대로 노출된다.) 지원 형식: md · pdf.
- ③(동기화·검색)은 실제 Notion API 호출이(목록 조회는 서버 캐시만), ④(노션 → 콘텐츠)·⑤(리뷰 생성)는
  실제 Notion API·LLM 호출이 발생한다 (`AI_PROVIDER` 설정에 따라 과금 주의).
- ⑤ 리뷰 생성은 fileId(콘텐츠)를 입력으로 받는다 — ④에서 먼저 fileId를 확보해야 한다.
  ⑦ 시험은 ⑤가 만든 folderId로 생성한다(각 단계에서 다음 단계 입력이 자동으로 채워진다).
