# 문득 개발자 콘솔 (로컬 전용, `workbench/ui`)

앱 API 흐름 검증·생성 미리보기 실험·청킹 파이프라인 비교를 한 페이지에서 하는 **개발자용 브라우저 콘솔**이다.
빌드 없는 바닐라 HTML/CSS/JS 이며, **서버 JAR 에 포함되지 않는다**. 리포 루트 `workbench/ui/` 에 두고 로컬 `docker/docker-compose.override.yml` 이 컨테이너에 마운트해 `spring.web.resources.static-locations` 로 `/workbench/**` 에 얹는다. dev·prod 배포 환경에는 이 파일이 없으므로 `/workbench` 는 404(무토큰 401)다.

## 목적·범위

- **목적**: 앱이 쓰는 REST 엔드포인트를 같은 오리진에서 단계별로 호출해 계약을 눈으로 확인하고(서버 워크플로우),
  생성 파이프라인의 실험 API를 파일 단위로 돌려 보고(청킹 미리보기), 여러 청킹 파이프라인을 한 번에 비교하고(퀴즈 생성 테스트),
  문장 청킹을 추적하고(문장 청킹 추적), 전사→청킹→개념→생성→필터를 프롬프트·모델을 바꿔 가며 단계별로 들여다보고(단계 파이프라인),
  회전된 쪽을 OpenAI Decisions API 가 바로 세울 수 있는지 잰다(회전 판정).
- **게이트**: `app.dev-api.enabled=true`(dev 프로파일 기본, 환경변수 `DEV_API_ENABLED`)일 때만 `/api/dev/**` 컨트롤러가 등록된다.
  꺼져 있으면(운영 기본) `/api/dev/config` 는 **404** 이고 `/api/dev/**` 는 무토큰 401·토큰 404 다. 페이지 자체는 게이트와 무관하게 서버가 서빙하지 않는다.
- **비범위**: 자동화된 UI 테스트는 없다. 통합 테스트(`DevConsolePageIntegrationTest`)는 서버가 페이지를 서빙하지 않는 것만 검증하며, 탭 동작은 수동 체크리스트로 본다.

## 실행

| 환경 | 방법 | 주소 |
|------|------|------|
| 로컬 | `docker compose up`(`docker/README.md`, override 가 `workbench/ui` 마운트) | `http://localhost:8766/workbench/index.html` |
| dev·prod | 서빙하지 않음 — 페이지가 JAR 에 없다 | 없음 |
| 운영 유사 검증 | 프로파일 없이 `DEV_API_ENABLED=false` 로 기동 | `/dev`·`/api/dev/config` 가 404 인지, 앱 API 는 정상인지 확인 |

`/workbench/index.html` 을 직접 연다(리다이렉트 없음). 마운트된 파일이라 수정 후 새로고침이면 최신이다.

## 사전 조건

1. **GCP 승인된 자바스크립트 원본** — 콘솔이 쓰는 웹 클라이언트(`app.workbench.google-client-id`, `/api/dev/config` 의 `googleClientId`)에
   `http://localhost:8080` 과 `https://api-dev.moondeuk.kr` 이 등록돼 있어야 구글 로그인 버튼이 뜬다. (구 `http://localhost:8765` 는 더 이상 필요 없다.)
2. **클라이언트 ID 허용 목록** — 같은 클라이언트 ID 가 `app.auth.google.client-ids`(`GOOGLE_WEB_CLIENT_ID`)에 포함돼야 `POST /api/auth/google` 이 401 을 내지 않는다.
   로컬 `docker/.env` 와 dev ECS 값이 같아야 한다.
3. **S3 버킷 CORS** — 서버 워크플로우 탭 4단계 파일 업로드는 presign URL 로 브라우저가 S3 에 **직접 PUT** 한다. 버킷 CORS 가 위 두 오리진의 `PUT` 을 허용해야 한다.
4. dev·로컬에서 실제 Bedrock 과금이 발생하는 카드(적층 생성, 워크벤치 실행, 단계 파이프라인 실행)는 필요할 때만 누른다.

## 탭 설명

### 서버 워크플로우 (`e2e.js`, id 접두사 `e2e-`)
앱 클라이언트가 호출하는 순서대로 카드가 놓여 있다. 각 카드의 결과가 다음 카드 입력을 자동으로 채운다.

| 카드 | 내용 |
|------|------|
| 1단계 · Google 로그인 | `POST /api/auth/google` → 토큰 표시, 재발급(`/refresh`)·로그아웃(`/logout`) |
| 1.5단계 · 약관 동의 | 신규 가입 428 → `agreedTermsVersion` 재요청, 기존 회원 미동의 → `GET/POST /api/members/me/terms(/agree)` |
| 2단계 · 노션 연결 | 연결 목록·인가 URL·새 탭 인가 후 연결 개수 변화 자동 감지(3초) |
| 3단계 · 노션 목록 | 동기화(202)·봉투 목록 전 페이지 수집·서버 검색 |
| 4단계 · 콘텐츠 확보 | 노션 페이지 → 콘텐츠 / 파일 presign → S3 PUT → complete (md·pdf·txt·doc·docx·ppt·pptx) |
| 5단계 · 리뷰 생성 | `POST /api/reviews`(202) → `GET /api/reviews/jobs/{jobId}` 2초 폴링 → folderId |
| 6단계 · 오늘의 복습 | `GET /api/reviews/today` → 등급 버튼으로 `POST …/cards/{quizId}/complete` |
| 6.5단계 · 회독 풀이·리포트·재생성 | 폴더 퀴즈 조회 → 보기 클릭/전체 풀기로 `attempt` → 리포트 목록·상세 → (무료 체험) → `regenerate`(202) 폴링 → 새 세트 자동 재조회 |
| 7단계 · 시험 | 생성·목록·세션·답안 PATCH·제출·결과·재시작·삭제 |
| 만능 요청 콘솔 | 전용 UI 없는 경로를 메서드·본문·인증 여부 골라 직접 호출 |

### 재생성 테스트 (`regen.js`, 접두사 `rg-`) — DEV-634
약점 기반 후속 퀴즈 재생성을 한 화면에서 반복한다. 왼쪽(목록) + 오른쪽(작업) 배치.

| 카드 | 내용 |
|------|------|
| 로그인·프리미엄 | 토큰은 서버 워크플로우 탭과 **같은 키(`dev.e2e.tokens`) 공유** — 한 번 로그인하면 두 탭 모두. 401 이면 `refresh` 로 1회 재발급 후 재시도. 프리미엄 상태·켜기/끄기(dev 토글, 아래) |
| 퀴즈 세트 | `GET /api/quiz-folders`(예시 폴더 제외). 파일 하나를 presign → S3 PUT → complete → `POST /api/reviews` → 잡 폴링으로 생성하면 목록 재조회·자동 선택 |
| 회독·재생성 이력 | `GET /api/reviews/reports?folderId=` + 리포트 상세 전부 캐시. **재생성 판정** = 연속 리포트의 `quizResults` quizId 집합이 서로소(세트 교체) / 마지막 리포트는 dev 조회의 `regeneratedAt` 이 완료 이후. 둘 중 하나라도 TEASER 면 "프리미엄 필요". 진행 중 회독·재생성 잡도 표시 |
| 현재 세트 | dev 조회의 활성 문항을 **주제 › 개념** 으로 묶은 표. 개념마다 오답 개수(기본 0)를 정하면 앞에서부터 그만큼 AGAIN(정답 아닌 첫 보기), 나머지 GOOD 으로 **문항 전부** `attempt`(첫 건 단독 → 동시 4건, 실패 1회 재시도, 시작 전 1초 대기). 개념 없는 문항은 입력 불가. 풀이 뒤 리포트 재조회(안 늘면 2초 뒤 재조회 → 마지막 문항 재attempt) |
| 재생성 | 선택 리포트의 `regenerate`(PREMIUM/FREE_TRIAL/LOCKED/UNAVAILABLE)에 따라 무료 체험·재생성 버튼. 202 → `GET /api/reviews/jobs/{jobId}` 2초 폴링 → SUCCEEDED 면 세트·이력 재조회, 비교 쌍을 "기준 리포트 ↔ 새 세트"로 |
| 비교 | 쌍 탭("N회독 세트 ↔ 재생성 #k", "세 열 모두"). 왼쪽 = 기준 리포트의 문항(정오답·고른 보기, 삭제돼도 리포트에 남음), 오른쪽 = 다음 회독 리포트 문항 또는 현재 활성 세트. 기준 리포트에서 오답이던 개념명에 "약점" 배지. 행 클릭 → 보기·정답 펼침 |

- **프리미엄 토글은 로컬 DB 의 `member_subscription` 을 바꾼다** — 본인 행의 `expires_at` 을 +30일/−1초, `store=DEV_TOGGLE`. 무료 체험 카운터는 안 건드린다.
  운영 차단 두 겹: `@DevApi`(`app.dev-api.enabled`) **+** `app.dev-api.premium-toggle.enabled`(기본 false, `application-dev.properties` 만 true). 프로퍼티를 끈 컨텍스트에서 404 를 테스트로 고정(`DevPremiumToggleDisabledApiTest`).
- **개념이 있어야 돌아간다** — 개념별 표·약점 재생성은 `quiz.concept_id` 가 필요하다. `cluster` 생성 경로는 개념을 추출만 하고 저장하지 않으므로 로컬 `docker/.env` 의 `GENERATION_PIPELINE=staged`(dev 와 같음)로 생성한 폴더를 쓴다.
  md 는 병합 상한 3000자 → 3청크 이상(약 7000자 이상)이어야 통째 생성으로 빠지지 않는다.
- 서버가 재생성 세대 이력을 따로 저장하지 않으므로 이력·비교는 전부 리포트 상세로 복원한다(리포트당 재생성 1회라 1:1).

### 청킹 미리보기 (`previews.js`, 접두사 `pv-`)
독립 로그인 + 형식별 파일 목록(`GET /api/dev/workbench/files?fileType=MD|PDF|TXT|DOC|DOCX`) + 카드 4개.

| 카드 | 엔드포인트 | 입력 |
|------|-----------|------|
| 4.5 분할(청킹) 미리보기 | `POST /api/dev/previews/split` | MD fileId, `minChars`/`maxChars`/`forceMergeChars`(비우면 서버 기본) |
| 4.6 적층(롤링 요약) 생성 | `POST /api/dev/previews/stacked-generate` | MD fileId, `summaryModelId`(설정 `summaryModels`), 4.5 카드의 병합 크기 재사용 |
| 4.7 PDF 분할 미리보기 | `POST /api/dev/previews/pdf-split` | PDF fileId, `maxSliceBytes` 또는 `pagesPerSlice`(동시 지정 400) |
| 4.8 입력 토큰 계산 | `POST /api/dev/previews/token-count` | 현재 형식 fileId, `modelId`·`userPrompt`(선택) |

각 카드의 *fileId 직접 입력* 이 비어 있지 않으면 목록 선택보다 우선한다.

### 퀴즈 생성 테스트 (`workbench.js`, 접두사 `wb-`)
청킹 파이프라인 비교 실행 도구(DEV-442 · 실행 슬롯·채점 DEV-417). 이 탭에는 요청/응답 로그 패널이 없다(`createApiClient` 에 `logEl: null`). 독립 로그인 후:

0. **소스 준비** — 이 탭 안에서 파일 업로드(`POST /api/content/files/presign` → S3 직접 PUT → `/files/{contentId}/complete`, md·txt·pdf·ppt·pptx)
   또는 노션 페이지 → 콘텐츠(`GET /api/connections`·`/notion/authorize-url`(새 탭 인가 후 3초 간격 연결 개수 감지)·`POST /api/connections/{id}/sync`·
   `GET /api/content/sources/notion/items`(전 페이지 수집, 제목 로컬 필터)·`POST /api/content/notion`). 성공하면 파일 목록을 다시 읽어 새 fileId 를 자동 선택한다.
   서버 워크플로우 탭 2~4단계의 축약판이며 이 탭 토큰·`api()` 래퍼(401 자동 로그아웃·약관 재시도)를 쓴다. 다른 탭과 상태 공유 없음.
1. **공통 조건** — 파일(MD·TXT·PDF·PPT·PPTX 목록을 형식별로 불러 합침, `[형식]` 표기), 총 문항 예산(비우면 운영 생성 예산 `defaultTotalBudget` = `CLUSTER_TOTAL_BUDGET`, 기본 30),
   **모델은 공통 조건이 아니라 슬롯마다 고른다**(아래 2). 드롭다운 후보는 `/api/dev/config` 의 `generationModels`·`summaryModels`·`transcribeModels`, "(기본: …)" 은 서버 기본값
   (`defaultGenerationModel` = 운영 생성 모델(`app.review.generation.cluster.generation-model-id` = `CLUSTER_GENERATION_MODEL_ID`, DEV-590), `defaultSummaryModel` = `app.workbench.default-summary-model`(운영 클러스터 요약 모델 설정), `defaultTranscribeModel` = 서버 `PDF_TRANSCRIBE_MODEL_ID`, 모두 운영 현황과 같다).
   생성·요약 후보에는 **OpenAI 모델**(`openai:gpt-6.1-sol`·`openai:gpt-6-luna`, 접두사 `openai:`)이 섞여 있다 — 서버 `RoutingLlmClient` 가 접두사로 OpenAI Responses API(`app.ai.openai.*`)에 보내고,
   그 외는 Bedrock 이다(`openai.gpt-oss-*` 는 Bedrock 호스팅). 로컬은 `docker/.env` 의 `OPENAI_API_KEY`, dev·prod 는 ECS 시크릿이 키를 주입하며 키가 비면 그 슬롯만 설정 예외로 FAILED 다.
   OpenAI 호출도 Bedrock 과 같은 `GenerationRetry`(스로틀·5xx·연결 오류·JSON 파싱 실패 재시도, 절단·타임아웃 제외)를 타고, Langfuse 비용은 접두사를 뗀 모델명으로 집계된다. reasoning 강도는 서버 설정 `app.ai.openai.reasoning-effort`(기본 low — 생성 지연 절반)로 정해진다.
   청킹 병합 min/max/force(비우면 서버 기본값, 프리셋 버튼 "기본 300/3000/100"·"DEV-417 레시피 500/3000/150").
   **pdf·ppt·pptx 는 분할 대신 운영 페이지 텍스트 변환**(`PdfTranscriptionService`, DEV-422 — 창 크기·겹침·모델은 서버 설정)로 청크를 만든다.
   텍스트 변환은 실행 시작(202) 뒤에 돌아 그동안 `chunkCount` 가 0("텍스트 변환 중…" 표시)이고, 실패하면 실행이 `FAILED` 다. 청킹 병합 값은 적용되지 않아 요청에 싣지 않는다.
   **텍스트 변환 모델**은 pdf·ppt·pptx 를 고르면 슬롯 카드에 나타나는 드롭다운에서 **슬롯마다** 고른다 — 같은 모델을 고른 슬롯끼리 변환 1회·청크 공유, 모델이 다르면 슬롯별 청크 세트가 달라
   응답 `slotChunkCounts`(슬롯 키 → 청크 수)와 타임라인 트랙이 슬롯별 청크 수를 쓴다(`chunkCount` 는 최대값). (`/api/dev/config` 의 `transcribeModels`·`defaultTranscribeModel`, `openai:` 모델은 PDF 를 `input_file` 로 첨부해 OpenAI Responses API 로 변환,
   요청 `transcribeModelId`, 기억 키 `dev.workbench.trModel`). 생략 시 서버의 `PDF_TRANSCRIBE_MODEL_ID`. 실제 쓴 모델은 실행 결과 `transcribeModelId` 에 남는다.
   같은 파일·같은 모델은 S3 텍스트 변환 캐시를 재사용한다. 텍스트 변환 LLM 비용은 LangSmith 에서 슬롯과 별도 키 `transcribe` 로 집계돼 상태 줄에 표시된다.
2. **파이프라인 팔레트 → 실행 슬롯** — 팔레트 카드의 "슬롯에 추가"로 슬롯(최대 4개)을 만들고 슬롯 카드 안에서 옵션을 바꾼다
   (semantic: target·max·min 자 / cluster: 클러스터당 최소 문항 — 목표 min(개념 수, 예산)을 클러스터 분량 비례로 나누고, 배분은 결과 메타 "문항 배분 [..]"에 표시 /
   **staged**: "단계 파이프라인" 탭과 같은 꼬리(문장 청킹 → 청크별 개념 → 생성 → LLM 필터)를 슬롯으로 — 청킹 5옵션·청크당 개념 상한·개념당 생성/유지 수·모델(개념·생성·**필터** `filterModelId`)·
   프롬프트 6종(개념·생성·필터 × 시스템·사용자, `type: "text"` textarea, 비우면 서버 기본). 전사는 공통 전사라 전사 프롬프트·창은 못 바꾼다. 결과는 개념 실험과 같은 메타(전역 개념 번호, 구간 = 문장 청크,
   `removedQuizzes` 의 규칙 `FILTER`/`OVERFLOW`, `verify` 요약)라 "개념 → 조각 → 문항"·제거 패널·잘못 제거 라벨이 그대로 보인다).
   **호출 역할별 모델** — 슬롯 옵션 `summaryModelId`·`generationModelId`·`importanceModelId`(세그먼트 중요도 평가)·`conceptModelId`(개념 추출)·`verifyModelId`(규칙 판정)로
   파이프라인 안의 LLM 호출마다 모델을 따로 고른다(드롭다운 "(기본)" = 공통 조건의 실행 기본 모델, importance·concept 미지정은 생성 모델을 따르며 후보는 생성+요약 목록 합집합). 요약 모델은 semantic 에서만 쓰인다(cluster 는 UI 에서 k 방식이 concepts 고정).
   같은 파이프라인을 다른 옵션으로 여러 번 넣을 수 있고, 서버가 `id#n` 키를 붙인다. 옵션 정의는 `PIPELINE_SPECS`(설정에만 있고 여기 없는 파이프라인은 옵션 없이 추가 가능).
   실행 → `POST /api/dev/workbench/runs` body `{ fileId, totalBudget?, split?, slots: [{pipeline, options}] }` (`summaryModelId`·`generationModelId`·`transcribeModelId` 는 실행 기본값으로 선택 — UI 는 보내지 않고 슬롯 옵션으로만 지정).
3. **진행** — `GET /api/dev/workbench/runs/{runId}` 를 `RUNNING` 동안 2초 간격 폴링. 상태 칩(마우스 올리면 슬롯 옵션 요약) + 슬롯별 소요 시간.
4. **비교** — 세그먼트 타임라인(cluster 는 청크마다 소속 클러스터 번호), 슬롯별 결과 열: 옵션 전부 한 줄씩(기본값은 "(기본)" 표기) · 지표 표(문항 수·위치 십분위·중복·추정 토큰·지연·그룹 수·LLM 호출·채점) ·
   문항(출처 청크 배지 + PASS/FAIL 채점 버튼) · 배분 근거 · 메타(semantic 인접 거리 막대·cluster k 결정·병합 거리·개념 목록·LLM 호출 표), 원본 JSON 보기/다운로드.
5. **채점** — 문항의 PASS/FAIL 토글(같은 버튼 재클릭은 해제) → 400ms 디바운스로 `PUT /api/dev/workbench/runs/{runId}/grades` 저장. FAIL율이 지표 "채점" 행에 반영된다.
6. **비용** — `POST /api/dev/workbench/runs/{runId}/costs` 로 LangSmith 실사용 토큰·비용·문항당 비용을 지표에 반영(트레이스 지연 시 몇 초 뒤 재시도).

마지막에 고른 예산·청킹 값·슬롯 구성(모델 포함)은 `dev.workbench.budget`·`split`·`slots` 에 기억된다.

### 문장 청킹 추적 (`sentence.js`, 접두사 `sc-`)
워크벤치 `sentence` 파이프라인(문장 임베딩 백분위 임계 청킹 + 청크별 비례 직접 생성)의 **청킹만** 돌려 결과를 추적하는 탭. `POST /api/dev/previews/sentence-split` 하나를 호출하며
생성 LLM 호출이 없다(pdf·ppt·pptx 는 운영 텍스트 변환 LLM 1회, S3 캐시 재사용). 파이프라인과 같은 `SentenceChunker` 를 쓰므로 여기서 본 청크가 생성에 들어가는 청크와 같다.

1. **파일·옵션** — MD·TXT·PDF·PPT·PPTX 목록(형식별 호출 후 합침). pdf·ppt·pptx 면 변환 모델 드롭다운(`/api/dev/config` 의 `transcribeModels`)이 나타난다.
   옵션은 슬롯 옵션과 같은 키: `percentile`(임계 백분위, 기본 95 — 거리 분포의 이 백분위를 **초과**하는 경계만 컷), `maxChars`/`minChars`(청크 크기 보정, 기본 4000/300),
   `minFragmentChars`(이보다 짧은 문장은 이웃 문장에 병합, 기본 20), `window`(경계 창, 1=인접 쌍·2+=TextTiling 창 평균). 비우면 서버 기본값, 입력값은 `dev.sentence.opts` 에 기억.
2. **결과** — 요약 줄(원본 청크 → 문장 → 청크 수, 임계값, median/MAD, 임계 컷 수 → 크기 보정 후 컷 수, 과대 청크),
   **경계 거리 막대**(막대 = 문장 i|i+1, 점선 = 임계, ✂ = 최종 컷, 흐린 강조 = 임계는 넘었지만 min 병합으로 사라진 컷),
   **추적**(청크마다 문장을 순서대로 나열하고 문장 사이 줄에 거리와 컷 사유 — "임계 초과 → 컷" / "임계 이하지만 max 초과 재분할 → 컷" / "임계 초과였으나 min 미만 병합 → 유지" / "임계 이하 → 유지"),
   **청크 전문**(생성 입력 텍스트 그대로), 원본 JSON 보기·다운로드.

응답 형태: `{fileType, transcribeModelId, sourceChunkCount, sentenceCount, chunkCount, percentile, threshold, window, maxChars, minChars, minFragmentChars, median, mad,
distances[], initialCuts[], finalCuts[], oversizedSegments[], sentences:[{index, sourceChunk, page, chars, text, distanceToNext, cut}], chunks:[{index, sentenceStart, sentenceEnd, chars, sourceChunks[], text}]}`.
토큰은 `localStorage["dev.sentence.tokens"]`.

### 단계 파이프라인 (`staged.js`, 접두사 `sp-`)
**전사(창) → 문장 청킹 → 청크별 개념 추출 → 문항 생성 → LLM 필터** 를 단계별로 돌리고 모든 중간 산출물을 보는 실험 탭. 운영 생성 경로와 별개인
`/api/dev/staged` 전용 오케스트레이션(`StagedRunService`)을 쓰며, **프롬프트 8종(단계 4개 × 시스템·사용자)·단계별 모델 4종·옵션을 여기서 편집해 요청에 싣는다**(비운 항목은 서버 기본).
결과는 서버가 JSON 파일로 저장해 재기동 뒤에도 runId 로 다시 열 수 있다.
파일 카드에 업로드 줄이 있다 — `POST /api/content/files/presign` → S3 직접 PUT → `/files/{contentId}/complete` (서버 워크플로우 탭 소스 준비와 같은 흐름, pdf·ppt·pptx 만).
올리면 목록을 새로고침하고 그 파일을 선택한다. 버킷 CORS 가 이 오리진의 PUT 을 허용해야 한다.

| 엔드포인트 | 용도 |
|-----------|------|
| `GET /api/dev/staged/defaults` | 프롬프트 8종 원문·자리표시자 목록·옵션 기본값·모델 기본값 — 프롬프트 textarea·옵션 placeholder·"(기본: …)" 표기에 쓴다 |
| `POST /api/dev/staged/runs` (202) | `{fileId, label?, options?{…}, models?{transcribe,concept,generate,filter}, prompts?{8키}}` → `{runId, status}` |
| `GET /api/dev/staged/runs/{runId}` | `StagedRunResponse`(설정 echo·전사·청킹·청크 결과·`quizzes`·`summary`) — RUNNING 동안 2초 폴링. 404 없음·403 남의 실행 |

1. **파일 · 옵션 · 모델** — **PDF·PPT·PPTX 만**(`GET /api/dev/workbench/files?fileType=` 형식별 호출 후 합침, md·txt 는 전사가 없어 대상 밖).
   옵션은 전사 창(`pagesPerWindow` 기본 5, `overlapPages` 기본 0 — 0|1 만, 2 이상·창 이상은 400) / 문장 청킹 5종(문장 청킹 추적 탭과 같은 키, 기본값은
   백분위 99·청크 최대 5,000자·최소 500자로 이 탭 전용) / `maxConceptsPerChunk`(기본 없음 — 비우면 상한 없이 모델이 정한 개수 그대로, 주면 응답을 그만큼 절삭)·`quizzesPerConcept`(개념당 생성 수, 기본 3)·`keepPerConcept`(개념당 유지 수,
   기본 1 — 필터가 매긴 `score`(0~100) 순으로 상위 M개만 남기고 나머지는 `overflow` 로 제거, 추가 LLM 호출 없음. 전부 남기려면 큰 값). 비우면 서버 기본(placeholder 에 표시), 요청에는 채운 키만 싣는다.
   모델 select 4개 — 전사 후보는 `/api/dev/config` 의 `transcribeModels`, 개념·생성·필터는 `generationModels`. 첫 항목 "(기본: …)" 은 `defaults.models` 값
   (네 단계 모두 `app.workbench.staged.default-model-id`, 기본 `openai:gpt-6-luna`). 기본값은 2026-10-16 실험 설정(`staged-050c58cd`)을 옮긴 것.
   입력값·모델 선택은 `dev.staged.opts` 에 기억.
2. **프롬프트** — 로그인하면 `defaults.prompts` 로 textarea 8개를 채운다. 편집본은 `dev.staged.prompts` 에 기억돼 새로고침 뒤에도 유지되며(저장본이 있으면 기본값 대신 채움),
   "기본값 복원"(항목별)·"전체 기본값 복원" 이 서버 기본으로 되돌리고 저장본을 지운다. 기본값과 다른 항목만 요청 `prompts` 에 싣는다(배지 "편집 n개").
   `{name}` 자리표시자만 치환되고 그 외 중괄호는 보존된다. 기본값: 개념은 지식 노드 지시문(`staged-concept-system.st`·`staged-concept-user.st`, 노드를
   "제목: 요약 | 메커니즘: … | 조건·트레이드오프: …" 한 줄로), 생성 시스템은 v5(`quiz-system-v5.st`), 생성 사용자는 `staged-generate-user.st`(근거 원문 `evidence` 지시 포함),
   필터 사용자는 완화된 규칙표 판정(`staged-filter-user.st`), 필터 시스템은 JSON 전용 공용 문구(`cluster-extract-system.st`). 응답 형식은 프롬프트와 무관하게 스키마가 강제한다.

   | 키 | 자리표시자 | 뜻 |
   |----|-----------|----|
   | `transcribeSystem` | 없음 | 전사 시스템(창마다 동일) |
   | `transcribeUser` | `{n}` | 창의 페이지 수 |
   | `conceptSystem` | 없음 | 개념 추출 시스템(역할·답변 형식) |
   | `conceptUser` | `{document}` | 청크 원문 |
   | `generateSystem` | 없음 | 문항 생성 시스템 |
   | `generateUser` | `{document}` `{concepts}` `{perConcept}` | 청크 원문, 번호 붙인 개념 목록, 개념당 문항 수 |
   | `filterSystem` | 없음 | LLM 필터 시스템(검수자 역할·답변 형식) |
   | `filterUser` | `{document}` `{concepts}` `{quizzes}` | 청크 원문, 개념 목록, 번호 붙인 생성 문항 |

3. **실행** — `POST …/runs` 202 → runId → 폴링. 배지 전이: `전사 중…` → `청킹 중…` → `청크 n/m`(n = 끝난 청크) → `통과 k / 생성 g · N.Ns`, 실패는 `실패: error`.
   문항마다 생성 모델이 옮긴 근거 원문(`evidence`)을 서버가 청크 문장에서 찾아(`EvidenceLocator` — 공백·문장부호·마크다운 기호를 지우고 비교, 조각의 80% 이상 겹치면 일치)
   그 문장의 쪽수(`pages`)를 붙인다. 쪽수는 전사 단계가 페이지마다 단 `<<<PAGE n>>>`(n = 창 시작 페이지 + 응답 위치 − 1, 판독 불가 페이지도 위치는 센다)에서 온다.
   전사 응답의 항목 수가 보낸 쪽수보다 적은 창(모델이 페이지를 통째로 건너뜀 — 그 뒤 쪽수가 당겨진다)은 한 쪽짜리 슬라이스로 쪽마다 다시 전사해 쪽수를 확정한다
   (전사 창 표 비고 "쪽 누락 → 쪽별 재전사", 그만큼 전사 호출이 늘어난다).
   못 찾으면 `evidenceMatched=false` — "근거 불일치" 배지와 청크 전체 쪽수를 보인다(근거를 지어냈을 수 있다는 신호).
   청크 카드의 판정 줄은 ✓ 통과 / ✗ 제거(필터 탈락) / △ 유지 상한 초과(필터는 통과, 점수순에 밀림)로 구분하고 점수 배지를 함께 보인다. 요약의 `removed` 는 둘을 합한 값, `overflow` 는 상한 초과만.
   400(옵션 범위·md 파일)·403·404 는 메시지를 오류 줄에 보여 준다. 폴링 응답은 로그에 쌓지 않고 마지막 응답만 남긴다. "지난 실행 열기"에 runId 를 넣으면 같은 경로로 연다.
4. **결과** — 요약 줄(상태·라벨·fileId·모델 4종 / 창 수·빈 창·전사 글자 수·문장·청크·개념·생성·통과·제거·정제 탈락·청크 완료/실패/건너뜀·소요) → 접힌 **실행 설정**(서버가 기본값을 채운 옵션·모델·프롬프트 echo, 편집된 프롬프트는 배지)
   → **최종 문항**(청크·개념 배지, 보기 4개 중 정답 강조, 아래에 쪽수 배지와 근거 원문) → 단계별 `details`: ① 전사 창 표(페이지 범위·글자 수·빈 창·ms) + 호출 기록 + 전사본 전문
   ② 청크 목록(번호·글자 수·문장 범위, 전문은 `details`) ③ 청크별 카드(상태 배지·실패 단계·오류·학습 목표·개념 목록·생성 문항 — 필터 `keep=false` 는 취소선 + 사유, 통과는 ✓ + 사유, 판정 없음 표시 — ·호출 기록 표 kind/model/토큰/ms·청크 원문)
   → 원본 JSON 보기·다운로드(`staged-<runId>.json`).

주의: **전사 캐시가 없다** — 실행마다 전사 LLM 호출이 창 수만큼 일어나고 개념·생성·필터도 청크마다 호출되므로 **실 과금**이다. 토큰은 `localStorage["dev.staged.tokens"]`.

### 트랙 비교 (`trackcompare.js`, 접두사 `tc-`)

트랙 라우터(DEV-630) 검증용. 파일 하나를 운영 단계 기본값(옵션·서버 프롬프트·운영 모델)으로 전사·문장 청킹한 뒤, 청크마다 **라우터 off(현행 프롬프트)** 와
**라우터 on(분류된 트랙 프롬프트)** 으로 개념 추출 → 생성 → 필터를 돌려 한 행에 나란히 보여 준다.

- API: `POST /api/dev/track-compare/runs` `{fileId, label?, noCache?}` → 202 `{runId}` · `GET /runs/{runId}`(2초 폴링) · `GET /runs`(본인 최신순 50개).
- 한 행 = 청크: 원문(접기) | 트랙 칩 + 분류 사유(폴백이면 점선 칩·"폴백" 배지) | off 개념·유지 문항 | on 개념·유지 문항. "필터 탈락·초과 문항도 보기"로 버려진 문항과 사유를 함께 본다.
- 요약 바: 트랙별 청크 수(칩을 누르면 그 트랙 청크만), 폴백 수, 유지 문항 수 off → on.
- 전사·청킹 캐시: `<app.workbench.output-dir>/track-cache/<fileId>-<key>.json`. key 는 전사 모델·창·겹침·전사 프롬프트·청킹 옵션의 해시라 같은 파일을 다시 돌리면 재전사·재임베딩이 없다("캐시" 배지). "캐시 무시"는 다시 만들어 덮어쓴다.
- 결과 파일: `<app.workbench.output-dir>/track-compare-<runId>.json`(재기동 후에도 "지난 실행"에서 연다).
- 비용: 청크당 개념·생성·필터를 두 번 + 분류 1콜(재시도 최대 2회) — 단계 파이프라인 실행의 약 2배.

### 회전 판정 (`rotation.js`, 접두사 `rt-`)

회전된 스캔·손글씨 PDF(2026-10-02 마법필기노트 `/Rotate 270` 환각)를 전사 전에 자동으로 바로 세울 수 있는지 재는 탭. **회전 결과만** 본다(전사·생성 없음).
쪽을 장변 px 로 렌더(PDF `/Rotate` 반영)한 뒤 시계 0·90·180·270 으로 돌린 시험을 만들어 OpenAI Decisions API(`POST /v1/decisions`, choice 질문, `gpt-6-luna` 전용 공개 베타)로 판정한다.

| 엔드포인트 | 용도 |
|---|---|
| `GET /api/dev/rotation/defaults` | 옵션·입력 문구·질문 지시 기본값, 기본 모델, 쪽 상한(40) |
| `POST /api/dev/rotation/runs` | 실행 시작(202, runId) |
| `GET /api/dev/rotation/runs/{runId}` | 2초 폴링·지난 실행 열기 |

1. **파일·옵션** — pdf·ppt·pptx 선택, 쪽 범위(최대 40쪽), **원본 보정각**(렌더한 원본을 시계 몇 도 돌려야 바로 서는지 — 정답 계산 기준, 정방향 문서는 0),
   장변 px(기본 1024), `detail`(기본 high), 방식(아래 둘), 모델(기본 `app.workbench.rotation.default-model-id` = `openai:gpt-6-luna`). 예상 호출 수·이미지 수를 바로 보여 준다. 입력값은 `dev.rotation.opts`.
   - **절대 판정**: 이미지 1장 → 시계 보정각 `0/90/180/270/unreadable`. 쪽마다 돌린 각도 4가지로 4회.
   - **4방향 비교**: `Image A:` 이미지 … `Image D:` 이미지 4장 → 바로 선 칸 `A~D/unreadable`. 쪽마다 정답 칸 위치를 바꿔 4회(칸 j 는 원본을 base + 90·(j − 정답 칸) 돌린 것).
     격자 1장으로 합치지 않는 이유: high detail 이 큰 격자를 768px 로 줄여 칸 해상도가 떨어진다.
2. **문구** — 방식별 입력 문구(이미지 앞 텍스트)·질문 지시. 선택지 설명은 서버 고정. 편집본은 `dev.rotation.prompts`.
3. **실행** — 배지 렌더 중… → 판정 n/m → 완료. 시험 하나의 호출 실패는 그 시험의 오류로만 남고, 렌더 실패(시작 쪽이 문서를 넘음 등)만 실행 FAILED.
4. **결과** — 방식별 정답률·응답·unreadable·거절·오류·평균 입력 토큰·평균 시간, **혼동표**(정답 행 × 선택 열),
   **문턱 표**(고른 선택지 확률 / confidence 가 문턱 이상인 것만 자동 회전한다고 볼 때의 커버리지·정답률 — 운영 문턱 근거),
   쪽별 표(원본 미리보기 + 시험별 썸네일: 모델이 본 방향, 초록 정답·빨강 오답·회색 unreadable/거절/오류, 마우스를 올리면 선택지별 확률).
   서버 파일 `rotation-<runId>.json`, 원본 JSON 보기(미리보기 생략)·다운로드.

5. **자동 보정**(`자동 보정 실행`, `options.mode = CORRECT`) — 원본 쪽마다 4방향 비교 1회(원본 0° 칸은 `page % 4` 로 돌려 위치 편향을 막음).
   고른 칸 확률이 **보정 문턱**(기본 0.7) 이상이고 각도가 0 이 아니면 그 쪽의 `/Rotate` 에 더해 보정 PDF 를 만든다(재렌더 없음 — 화질·텍스트 레이어·크기 그대로).
   결과는 쪽별 **보정 전·후 나란히**(배지: 시계 n° 회전 / 정방향 유지 / 문턱 미달 / 판단 불가, "돌린 쪽만 보기")와 **PDF로 비교**(원본 ↔ 보정본 iframe 두 칸).
   바이너리는 Bearer 로 fetch 해 blob URL 로 페이지 안에 그린다(다운로드 없음) — `GET /api/dev/rotation/runs/{runId}/pages/{n}`(원본 방향 JPEG), `/original`, `/corrected`.
   파일은 `rotation-<runId>/p<n>.jpg`·`corrected.pdf`.

주의: 판정 호출은 **실 과금**(입력 토큰만, 출력 무료). 2026-10-16 첫 실측(인쇄 슬라이드 3쪽): 4방향 비교 12/12, 절대 판정 9/12 — 시계 270 이 필요한 3건을 모두 90 으로 답함(90↔270 혼동). 자동 보정은 정방향 파일 3개 28쪽 전부 정방향 유지(확률 0.92~1.0, 쪽당 입력 3,164토큰·0.4~1.7s).
토큰은 `localStorage["dev.rotation.tokens"]`.

## 구조

```
src/main/resources/devconsole/
├── index.html      # 헤더 탭 3개 + <section id="tab-e2e|tab-previews|tab-workbench"> + 탭 전환기(인라인 ~10줄)
├── styles.css      # 다크 팔레트·카드·배지·로그·표 공통 + 워크벤치 전용(#tab-workbench 한정)
├── api.js          # window.createApiClient({storageKey, logEl}) → {call, getTokens, setTokens, clear, log}
├── auth.js         # window.mountGoogleLogin({clientId, container, onIdToken})
├── e2e.js          # 서버 워크플로우 탭 (IIFE)
├── previews.js     # 청킹 미리보기 탭 (IIFE)
├── workbench.js    # 퀴즈 생성 테스트 탭 (IIFE)
├── sentence.js     # 문장 청킹 추적 탭 (IIFE)
├── staged.js       # 단계 파이프라인 탭 (IIFE)
├── rotation.js     # 회전 판정 탭 (IIFE)
├── regen.js        # 재생성 테스트 탭 (IIFE, DEV-634)
└── README.md
```

- **탭 간 상태 공유 없음** — 로그인·토큰·로그·파일 목록·설정 전부 탭 로컬이다. 각 탭 IIFE 는 자기 `<section>` 안의 DOM 만 조회하고
  (`section.querySelector("#<접두사>-…")`), `createApiClient` 를 따로 만들며, `/api/dev/config` 도 탭마다 따로 읽는다(3회 감수). **로그인도 탭마다** 한다.
- **탭 전환** — `index.html` 의 전환기가 네 섹션의 `hidden` 만 토글하고 `document` 에 `dev:tab-shown`(`detail.tab`) CustomEvent 를 쏜다.
- **GIS 싱글턴 재마운트 규칙** — Google Identity Services 는 페이지 하나에 콜백 하나뿐이라 마지막 `initialize` 가 이긴다.
  그래서 각 탭은 `dev:tab-shown` 을 받을 때마다 `mountGoogleLogin` 으로 자기 컨테이너에 버튼을 다시 그린다. 보이는 탭의 버튼만 누를 수 있으므로 이 규칙만 지키면 다른 탭 토큰이 섞이지 않는다.
  이것이 탭 간 유일한 공유 자원이다.
- **`api.call` 계약** — 절대 throw 하지 않고 `{status, json, text, location}` 을 돌려주며 요청/응답 원문을 탭 로그에 쌓는다.
  워크벤치는 그 위에 `request()/api()` 를 얹어 non-2xx throw·401 자동 로그아웃·403 `TERMS_NOT_AGREED` 1회 재시도를 구현한다.
- **localStorage 키 3계열**

  | 탭 | 키 |
  |----|----|
  | 서버 워크플로우 | `dev.e2e.tokens` |
  | 재생성 테스트 | `dev.e2e.tokens` (서버 워크플로우와 공유 — 유일한 예외) |
  | 청킹 미리보기 | `dev.previews.tokens` |
  | 퀴즈 생성 테스트 | `dev.workbench.tokens`, `dev.workbench.model`, `dev.workbench.genModel` |
  | 문장 청킹 추적 | `dev.sentence.tokens`, `dev.sentence.opts` |
  | 단계 파이프라인 | `dev.staged.tokens`, `dev.staged.opts`(옵션·모델), `dev.staged.prompts`(편집한 프롬프트만) |
  | 회전 판정 | `dev.rotation.tokens`, `dev.rotation.opts`(옵션·방식·모델), `dev.rotation.prompts`(편집한 문구만) |

  값은 `{accessToken, refreshToken}` JSON. 구 키(`moondeuk_tokens`, `wb.token`, `wb.model`, `wb.genModel`)는 읽지 않는다.

## 커버하는 엔드포인트

**앱 API** (서버 워크플로우 탭, `API.md` 3장 기준 — 이 중 연결·노션 목록·콘텐츠·업로드 6종은 퀴즈 생성 테스트 탭 "소스 준비" 카드도 호출): `POST /api/auth/google`·`/refresh`·`/logout`, `GET/POST /api/members/me/terms(/agree)`,
`GET /api/connections`, `GET /api/connections/notion/authorize-url`, `POST /api/connections/{id}/sync`, `GET /api/connections/{id}/pages/search`,
`GET /api/content/sources/notion/items`, `POST /api/content/notion`, `POST /api/content/files/presign`·`/files/{contentId}/complete`,
`POST /api/reviews`, `GET /api/reviews/jobs/{jobId}`, `GET /api/reviews/today`, `POST /api/reviews/cards/{quizId}/complete`,
`GET /api/quiz-folders/{folderId}/quizzes`, `POST /api/reviews/cards/{quizId}/attempt`, `GET /api/reviews/reports(?folderId=)`, `GET /api/reviews/reports/{reportId}`, `POST /api/reviews/reports/{reportId}/free-trial`·`/regenerate`,
`POST/GET /api/exams`, `GET/DELETE /api/exams/{id}`, `PATCH /api/exams/{id}/answers`, `POST /api/exams/{id}/complete`·`/restart`, `GET /api/exams/{id}/result`
(+ 만능 콘솔로 임의 경로).

**개발자용 API** (`/api/dev/**`, 20개)

| 메서드·경로 | 인증 | 쓰는 탭 |
|-------------|------|---------|
| `GET /api/dev/config` | 없음 | 모든 탭(클라이언트 ID·파이프라인·모델 후보) |
| `GET /api/dev/workbench/files?fileType=` | Bearer | 청킹 미리보기(형식 선택), 퀴즈 생성 테스트·문장 청킹 추적(MD·TXT·PDF·PPT·PPTX 각각 호출), 단계 파이프라인·회전 판정(PDF·PPT·PPTX) |
| `POST /api/dev/workbench/runs` | Bearer | 퀴즈 생성 테스트 |
| `GET /api/dev/workbench/runs/{runId}` | Bearer | 퀴즈 생성 테스트(2초 폴링) |
| `POST /api/dev/workbench/runs/{runId}/costs` | Bearer | 퀴즈 생성 테스트 |
| `PUT /api/dev/workbench/runs/{runId}/grades` | Bearer | 퀴즈 생성 테스트(채점 저장) |
| `POST /api/dev/previews/split` | Bearer | 청킹 미리보기 4.5 |
| `POST /api/dev/previews/stacked-generate` | Bearer | 청킹 미리보기 4.6 |
| `POST /api/dev/previews/pdf-split` | Bearer | 청킹 미리보기 4.7 |
| `POST /api/dev/previews/token-count` | Bearer | 청킹 미리보기 4.8 |
| `POST /api/dev/previews/sentence-split` | Bearer | 문장 청킹 추적 |
| `GET /api/dev/staged/defaults` | Bearer | 단계 파이프라인(프롬프트 원문·자리표시자·옵션·모델 기본값) |
| `POST /api/dev/staged/runs` | Bearer | 단계 파이프라인(202) |
| `GET /api/dev/staged/runs/{runId}` | Bearer | 단계 파이프라인(2초 폴링·지난 실행 열기) |
| `GET /api/dev/rotation/defaults` | Bearer | 회전 판정(옵션·문구·모델 기본값) |
| `POST /api/dev/rotation/runs` | Bearer | 회전 판정(202) |
| `GET /api/dev/rotation/runs/{runId}` | Bearer | 회전 판정(2초 폴링·지난 실행 열기) |
| `GET /api/dev/rotation/runs/{runId}/pages/{page}` | Bearer | 회전 판정(쪽 이미지 — 전후 비교·blob) |
| `GET /api/dev/rotation/runs/{runId}/original` | Bearer | 회전 판정(원본 PDF — PDF 비교 왼쪽) |
| `GET /api/dev/rotation/runs/{runId}/corrected` | Bearer | 회전 판정(보정 PDF — PDF 비교 오른쪽) |
| `GET /api/dev/workbench/regen/folders/{folderId}` | Bearer | 재생성 테스트(폴더 상태 + 활성 문항·주제·개념, 403 타인 폴더) |
| `GET /api/dev/workbench/regen/premium` | Bearer | 재생성 테스트(프리미엄 상태 — `premium-toggle` 프로퍼티까지 켜야 뜸) |
| `PUT /api/dev/workbench/regen/premium` | Bearer | 재생성 테스트(프리미엄 켜기/끄기 — 본인 `member_subscription` 만 변경) |

Swagger 는 dev 프로파일에서 그룹 `dev`(`/v3/api-docs/dev`)에 이 23개만, 그룹 `app` 에는 `/api/dev/**` 가 없다.

## 트러블슈팅

| 증상 | 원인·조치 |
|------|-----------|
| `/dev` 가 404 | 게이트가 꺼져 있다 — `SPRING_PROFILES_ACTIVE=dev` 또는 `DEV_API_ENABLED=true` 로 기동. `/api/dev/config` 도 함께 404 면 확실하다. |
| 구글 버튼이 안 뜨거나 "origin not allowed" | GCP 승인된 자바스크립트 원본에 현재 오리진(로그인 카드에 표시) 추가. `설정 조회 실패` 문구면 게이트 문제. |
| `POST /api/auth/google` 401 | 클라이언트 ID 가 `GOOGLE_WEB_CLIENT_ID`(`app.auth.google.client-ids`)에 없다. |
| 워크벤치가 갑자기 로그인 화면으로 돌아감 | 액세스 토큰 만료(401) → **자동 로그아웃**. 다시 로그인하면 된다(토큰은 15분). 서버 워크플로우 탭은 재발급 버튼으로 연장 가능. |
| 403 `TERMS_NOT_AGREED` | 약관 개정·미동의. 워크벤치·미리보기는 자동으로 `GET/POST /api/members/me/terms(/agree)` 후 1회 재시도, 서버 워크플로우는 1.5단계 버튼. |
| 4단계 파일 업로드가 S3 PUT 에서 실패(CORS/네트워크 오류, status 0) | 버킷 CORS 에 이 오리진의 `PUT` 허용. presign 은 성공하고 PUT 만 실패하면 거의 확실히 CORS. |
| 탭 A 로그인 후 탭 B 에서 버튼을 눌렀는데 A 토큰이 바뀜 | GIS 재마운트 누락 버그 — 해당 탭이 `dev:tab-shown` 에서 `mountGoogleLogin` 을 부르는지 확인. |
| 워크벤치 비용이 `미조회`/0건 | LangSmith 트레이스 지연 — 몇 초 뒤 "LangSmith 비용 불러오기" 재클릭. `⚠ 일부 미산정` 은 가격표 미등록 모델. |

### 새 실험(미리보기) 추가 방법
1. 서버: `/api/dev/previews/<name>` 엔드포인트를 `@DevApi` 컨트롤러(`GenerationPreviewController`)에 추가한다 — 게이트·springdoc `dev` 그룹에 자동 포함된다.
2. 프론트: `index.html` 의 `#tab-previews` 에 카드(`pv-` 접두사 id: 파일 select + fileId 직접 입력 + 파라미터 + 실행 버튼 + 결과 div + 상태 badge)를 추가하고,
   `previews.js` 의 `CARDS` 배열에 카드 키를 넣은 뒤 `$("btn<Name>").onclick` 핸들러를 기존 카드처럼 작성한다(`fileIdOf(card)`·`setBadge`·`preBlock` 재사용).
3. `README.md` 의 미리보기 표·엔드포인트 표에 한 줄 추가한다.

## 과생성 → 규칙 판정 → 제거 (개념 파이프라인 3갈래, 2026-10-14)

개념 파이프라인(cluster-concept·semantic-concept·llm-concept) 공통 옵션 `overgenerate`(기본 2)·`verify`(기본 켬)·`verifyModelId`(기본 생성 모델).
개념당 문항 × 배수를 생성하고, 생성 호출마다 판정 호출 1회(같은 원문·담당 개념 + 번호 붙인 문항)로 v5 규칙 위반을 받는다. 코드로 재는
규칙(Q1·Q2·Q3·A1·A6·A7)은 서버가 먼저 재고, 위반이 하나라도 있으면 제거, 남은 것 중 개념당 문항 수를 넘는 분량은 초과(OVERFLOW)로 제거.
규칙 ID 는 서버 `QuizRule` 과 같고, 판정 응답이 비거나 깨진 호출은 fail-open(제거 없음, `meta.verify.calls[].error`).

- 결과 열 지표: "생성 → 유지 (규칙 / 초과 제거)", "위반 규칙 상위", "잘못 제거 (사람)".
- "제거 문항 N" 패널: 규칙별 묶음으로 제거 문항을 보여 주고, 개념 행 아래에도 유지 문항 뒤에 회색·취소선으로 붙는다. 위반 배지에 마우스를 올리면 사유.
- 제거 문항의 "잘못 제거" 버튼은 `PUT …/grades` 에 키 `r<제거 목록 인덱스>`, 값 `WRONG_REMOVAL` 로 저장된다(판정기 오탐 집계용).
- `verify` 를 끄면 과생성만 하고 판정·코드 검사·초과 제거를 전부 건너뛴다(대조군). `overgenerate=1`·`verify=false` 가 PR #278 과 같은 동작.
- `scripts/compare_runs.py` 열: 생성·규칙제거·초과제거·잘못제거(사람).
