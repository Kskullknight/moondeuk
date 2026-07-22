# POST /api/reviews/notion 202 응답에 status 필드 추가

## 무엇을

`POST /api/reviews/notion`의 202 응답에서 각 잡 객체에 `status` 필드를 추가했다.

- 변경 전: `{ "jobs": [ { "notionPageId", "jobId" } ] }`
- 변경 후: `{ "jobs": [ { "notionPageId", "jobId", "status" } ] }`
- `status`는 `QuizGenerationStatus` enum 이름으로 직렬화되며(폴링 응답 `JobResponse`와 동일 방식), 잡 생성 직후 시점이므로 항상 `"PENDING"`이다.

## 어떻게

- `StartedJob`(application/dto)에 `QuizGenerationStatus status` 필드 추가.
- `ReviewService.startNotionGeneration`에서 `jobRepository.save(...)` 직후 `job.getStatus()`를 `StartedJob`에 담아 반환. 비동기 발사(`generateAsync`)는 그 이후에 일어나므로 응답 status는 항상 저장 시점 값(PENDING)이다.
- `StartedJobsResponse.StartedJobResponse`(api/dto)에 `status` 필드 추가 및 매핑.
- 테스트: `ReviewApiIntegrationTest`에 `$.jobs[*].status == "PENDING"` 단언 추가, `ReviewServiceTest`에 `StartedJob::status` 검증 추가. 전체 테스트 그린.
- 문서: `docs/plans/2026-07-21-notion-connection.md` 6절 응답 예시 갱신.

## 왜

E2E 계약(⑨ POST /api/reviews)은 동기 201 + 완성 문항 응답을 기대하지만, 백엔드는 비동기 잡 모델(202 + jobId)을 유지하기로 결정했다. 대신 클라이언트가 202 응답만으로도 각 잡의 시작 상태를 알 수 있도록 잡 티켓에 `status`를 포함시켰다. 요청 형태(`connectionId` + `notionPageIds` 배열)와 폴링 엔드포인트(`GET /api/reviews/jobs/{jobId}`)는 변경 없음.
