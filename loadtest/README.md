# 부하테스트 (DEV-524)

환경·런 스크립트는 moondeuk-infra `envs/loadtest`·`ops/loadtest.sh` 에 있다. 이 폴더는 앱과 같이 바뀌어야 하는 것만 둔다.

```
loadtest/
└── seed/   prepare 단계가 사전순으로 실행하는 시드 SQL (SET @seed_users := N; 이 앞에 붙는다)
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
