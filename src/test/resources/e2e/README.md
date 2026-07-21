# 노션 가져오기 수동 E2E 테스트 페이지

로그인 → 노션 연결 → 페이지 목록 조회/검색 → 페이지 가져오기(AI 문제 생성), 그리고
파일 업로드 → 파일 기반 문제 생성 전체 워크플로우를 브라우저에서 실제 입출력과 함께
확인하는 수동 테스트 도구입니다. 자동화 테스트가 아니며 테스트 클래스패스에서 사용되지 않습니다.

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
- `index.html` — 6단계 UI + 로그: ① Google 로그인(GIS) ② 노션 연결(init → 인가 → 자동 감지 폴링)
  ③ 페이지 목록 동기화(`POST /api/content/sources/notion/items/sync` → 202, 백그라운드 캐시 교체 — ADR 0010)
  + 목록 조회(`GET /api/content/sources/notion/items` — `{status, items}` 봉투; status가 IN_PROGRESS면
    잠시 후 다시 조회, COMPLETED면 목록 렌더. 항목 클릭 시 ④에 ID 자동 입력, 제목은 로컬 필터)
  + 서버 검색(`GET /api/content/sources/notion/items/search?query=` — 매칭 페이지 평면 목록, 클릭 시 ④에 ID 입력)
  ④ 페이지 가져오기(`POST /api/reviews`)
  ⑤ 파일 업로드(`POST /api/content/files` multipart, txt/md/pdf — 성공 시 ⑥에 fileId 자동 입력)
  ⑥ 파일로 문제 생성(`POST /api/reviews/from-file`) — 노션 연결 불필요, 로그인만 필요
  + 모든 요청/응답 원문 로그.

> 참고: `POST /api/reviews`는 블로그 소스도 받는다(`"sourceType": "BLOG"`, `externalId`에
> 공개 URL — 연결 불필요). 이 페이지의 UI는 Notion 플로우 전용이므로 블로그 소스는
> curl/Postman으로 시험한다. 계약은 `docs/API_SPEC.md` §4.1.

## 전제 조건

- 포트 **8765** 고정 — GCP OAuth 클라이언트의 승인된 자바스크립트 오리진에
  `http://localhost:8765`가 등록되어 있어야 Google 로그인 버튼이 동작한다.
- `index.html`의 `CLIENT_IDS`는 `.env`의 `GOOGLE_CLIENT_IDS`와 일치해야 한다.
- 3단계(동기화·검색)는 실제 Notion API 호출이(목록 조회는 서버 캐시만), 4단계는 실제 Notion API·LLM 호출이,
  6단계는 실제 LLM 호출이 발생한다 (`AI_PROVIDER` 설정에 따라 과금 주의).
- 5단계 업로드 파일은 API 서버의 `FILE_STORAGE_DIR`(기본 `./data/uploads`)에 저장된다.
