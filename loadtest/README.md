# 부하테스트 (DEV-524)

환경·런 스크립트는 moondeuk-infra `envs/loadtest`·`ops/loadtest.sh` 에 있다. 이 폴더는 앱과 같이 바뀌어야 하는 것만 둔다.

> **2026-11 계정 이전 뒤**: `envs/loadtest`·`ops/loadtest.sh` 는 구 AWS 계정 전용이라 더 이상 동작하지 않는다(moondeuk-infra README 의
> "구 계정용 코드"). 아래의 `./ops/loadtest.sh …` 명령과 "내부 ALB 경유"·"태스크 직결" 같은 설명은 그 환경 기준의 기록이다.
> 이 폴더의 시드 SQL 과 k6 시나리오는 그대로 쓸 수 있다 — k6 를 직접 실행하고 대상 주소만 바꾸면 된다.

```
loadtest/
├── seed/   prepare 단계가 사전순으로 실행하는 시드 SQL (SET @seed_users := N; 이 앞에 붙는다)
└── k6/     계단 시나리오. ./ops/loadtest.sh run <스크립트> 가 이 폴더째 k6 서버로 보낸다
```

## 시드 (`seed/01_members_quizzes.sql`)

`./ops/loadtest.sh prepare --seed-users 10000` 기준(로컬 MySQL 8.4 에서 약 7초):

| | 회원 | 폴더 | 퀴즈·카드 | 오늘 대상(채점 가능) |
|---|---|---|---|---|
| 활동 회원 (n ≤ N/10) | 1,000 | 2 / 5 / 9 | 40 / 120 / 325 (70% / 25% / 5%) | 40 / 60 / 100 — 합계 4.8만 장 |
| 배경 회원 (다음 N·3/10) | 3,000 | 1 / 2 / 5 | 17 / 35 / 110 (60% / 30% / 10%) | 3 / 5 / 10 |
| 빈 회원 | 6,000 | — | — | — |

합계(N=10000): 퀴즈 약 17만, 보기 약 68만, 카드 약 17만, 복습 기록 약 14만. 분포 근거는 운영 DB 실측(2026-10-06).

부하테스트 환경 전용이다. 앱 이미지·Flyway(`src/main/resources/db/migration`)에 들어가지 않고, infra `ops/loadtest.sh prepare` 만
loadtest RDS 에 실행한다. 실수로 다른 DB 에 흘려도 **회원이 한 명이라도 있으면 첫 문장에서 에러로 멈춘다**(조회만, 쓰기 없음).

k6 가 쓰는 약속:

- 활동 회원 n(1 … N/10)의 구글 ID 토큰: `sub = loadtest-user-<6자리 n>`, `email = lt<n>@loadtest.example.com`, `email_verified = true`
- 회원 ID `a0000000-0000-4000-8000-<n 16진수 12자리>`, 퀴즈 ID `c0000000-0000-4000-8000-<(n·1024 + i) 16진수 12자리>`
- 오늘 대상 카드는 한 번만 채점된다(두 번째는 409) — 채점 시나리오는 `GET /api/reviews/today` 로 받은 카드를 소진하며 돈다
- 약관 버전(`@terms_version`)은 `app.terms.current-version` 과 같아야 한다 — 바뀌면 시드도 고친다

## k6 계단 시나리오 (`k6/`)

부하를 계단처럼 올리며 칸마다 버텨 "어디서 꺾이는지"를 찾는다. 판정("터짐")은 그 시나리오 요청의 **p95 > 1초 또는 실패율 > 1%**,
생성은 **성공률 < 95% 또는 완료 p95 > 5분(앱 폴링 한도)** — 넘으면 런이 그 칸에서 멈춘다(30초·2분 유예).

| 스크립트 | 무엇을 | 계단(STEPS 기본) | 근거 |
|---|---|---|---|
| `a1-lockscreen.js` | `GET /api/reviews/today` + `/practice` | 초당 요청 5,10,20,40,80 | 잠금화면 동기화 — 운영 요청 대부분(추정) |
| `a2-grade.js` | `POST /api/reviews/cards/{id}/complete` | 초당 요청 5,10,20,40,80 | 유일한 잦은 쓰기. 환경당 한 번(시드 카드 소진) |
| `a3-refresh.js` | `POST /api/auth/refresh` | 초당 요청 5,10,20,40,80 | RS256 서명 CPU. 토큰 회전이라 VU = 회원 1:1 |
| `b-generate.js` | 업로드 → 생성 → 2초 폴링 | 동시 생성 1,2,4,8,16 (칸 5분) | 운영 입력 97% PDF, CPU 100% 구간 |
| `c-interference.js` | 동기화 고정(BG_RPS 8) + 생성 계단 | 동시 생성 1,2,4,8 (칸 5분) | 생성이 몰릴 때 일반 API 악화 |
| `b3-generate-multifile.js` | 잡 하나에 PDF `FILES_PER_JOB`(3)개 → 생성 → 폴링 | 동시 잡 1,2,3,4 (칸 3분) | 2026-10-09 prod OOM(한 잡 스캔 PDF 3개 동시 팬아웃) 재현·동시 파일 수별 힙 피크 측정 |

공통 env: `STEPS`, `HOLD`(기본 3m, B·C 5m), `RAMP`(30s), `SEED_USERS`(10000), `LOGIN_USERS`. 로그인은 setup 에서 끝내 측정에서 뺀다.
요청에는 `api` 태그를 붙인다(런 스크립트가 시스템 태그 url·name 을 빼므로 엔드포인트 구분은 이 태그로).

생성(B·C)은 `k6/samples/` 에 PDF 를 두고 `-e SAMPLES=samples/a.pdf,samples/b.pdf` 로 고른다(저장소에는 올리지 않는다, `samples/README.md`).
`IMAGE_RATIO`(0~1)만큼 이미지 경로(폴더 AI 제목)로 보낸다.

```
./ops/loadtest.sh run a1-lockscreen.js                       # 내부 ALB 경유
./ops/loadtest.sh run a1-lockscreen.js --direct              # 태스크 직결(ALB 빼고 앱만)
./ops/loadtest.sh run b-generate.js -e SAMPLES=samples/a.pdf --timeout-min 90
./ops/loadtest.sh run b3-generate-multifile.js -e FILES=samples/prod/a.pdf,samples/prod/b.pdf,samples/prod/c.pdf \
    -e FILES_PER_JOB=3 -e STEPS=1,2,3,4 -e LOGIN_USERS=100 --timeout-min 30   # 힙 피크는 Grafana JVM 패널에서 읽는다
```

로컬 검증(2026-10-07): MySQL 스크래치 DB(시드 1,000명·활동 100명) + 이 브랜치 앱 + 로컬 WireMock(infra build.py, 지연 없음) + k6 2.3.0(Docker),
짧은 계단으로 다섯 스크립트 모두 통과 — 로그인 100/100, 채점 150건 전부 204(409 없음), 갱신 149건 200, 생성 113/113 성공.

