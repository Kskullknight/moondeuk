# GET /api/connections 응답 슬림화

## 무엇을

`GET /api/connections`의 항목 스키마에서 `status`, `syncStatus`, `lastSyncedAt` 세 필드를 제거했다. 응답은 이제 `connectionId`, `workspaceId`, `workspaceName` 세 필드만 갖는다. 필드 이름은 백엔드 기존 이름을 유지했고, E2E 페이지(index.html)가 읽는 필드를 백엔드 이름에 맞췄다.

- `connection/api/dto/ConnectionResponse.java` — record에서 3필드 제거, `from()` 축소
- `connection/api/ConnectionApiIntegrationTest.java` — 제거된 필드를 검증하던 3곳을 다른 관측점으로 대체
- `src/test/resources/e2e/index.html` — 연결 목록 렌더의 `c.id`→`c.connectionId`, `c.displayName`→`c.workspaceName`, `c.externalAccountId`→`c.workspaceId`

## 어떻게

도메인(`NotionConnection`)의 `status`/`syncStatus`/`lastSyncedAt`은 그대로 두고 응답 DTO에서만 뺐다. 상태 전이를 목록 응답으로 검증하던 통합 테스트는 검증 의도를 유지한 채 관측점을 옮겼다:

- 콜백 후 SYNCED 수립: deeplink Location에서 `connectionId`를 추출해 `GET /api/connections/{id}/pages`의 `$.syncStatus == "SYNCED"`로 확인 (목록에서는 `connectionId`·`workspaceId`만 확인)
- 수동 재동기화 후 SYNCED: 같은 방식으로 pages 봉투의 `syncStatus`로 확인
- 검색 401 → REVOKED 영속: 같은 검색을 한 번 더 호출해 409를 단언 — REVOKED가 커밋됐다면 두 번째 호출은 노션에 나가기 전에 `ConnectionRevokedException`으로 끊긴다 (FakeNotionServer 에러 재큐잉 불필요)

`GET /{id}/pages`의 `PageListResponse`가 갖는 `syncStatus`/`lastSyncedAt`은 변경하지 않았다.

## 왜

E2E 계약 감사에서 목록 응답과 E2E가 읽는 형태가 어긋나 있었다(이름 3개 상이 + 백엔드만 갖는 필드 3개). 클라이언트가 목록에서 실제로 쓰는 값은 연결 식별자와 워크스페이스 표시 정보뿐이므로, 상태류 필드는 응답에서 제거해 계약을 최소화하고(동기화 상태는 pages 봉투에서 이미 제공) 이름은 백엔드 것을 기준으로 E2E를 맞추는 쪽을 택했다.
