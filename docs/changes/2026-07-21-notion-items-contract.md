# 노션 목록 조회를 E2E 계약(⑦)으로 정렬

## 무엇을

`GET /api/connections/{connectionId}/pages`를 제거하고 `GET /api/content/sources/notion/items?connectionId=<id>`로 교체했다.

- 봉투: `{syncStatus, lastSyncedAt, pages[]}` → `{status, items[]}` (`lastSyncedAt` 제거)
- 항목: 평면 `{id, parentId, objectType, title}` → 중첩 `{id, title, children:[{id, title}]}` (2계층 트리)
- `SyncStatus` enum 값: `SYNCING`→`IN_PROGRESS`, `SYNCED`→`COMPLETED` (도메인 전체 개명, DB 저장 문자열 포함)
- `connectionId` 쿼리 파라미터는 생략 가능: 단일 연결이면 그것을 사용, 없으면 409(`ConnectionRequiredException`), 여러 개면 400 (ADR 0011)
- 새 파일: `NotionItemController`, `NotionItemListResponse`, `NotionItemResponse`, `ConnectionRequiredException` / 삭제: `PageListResponse`
- 검색(`/pages/search`)·수동 동기화(`/{id}/sync`)는 별도 감사 항목이라 이번에 손대지 않았다

## 어떻게

도메인(`NotionPage` 캐시, 서비스의 2계층 평면 조회)은 그대로 두고 `NotionItemListResponse.from()`에서 parentId 기준으로 children을 접었다. enum은 와이어와 DB가 같은 문자열을 쓰므로 DTO 매핑 이중화 대신 값 자체를 개명했다(메서드명 `isSyncing`·`markSyncing` 등은 유지). URL은 content 네임스페이스지만 컨트롤러는 connection 패키지에 뒀다(노션 캐시 소유 도메인). `connectionId` 생략 시 해석은 `NotionConnectionService.findSole()`이 담당한다.

## 왜

E2E 계약 감사 ⑦: E2E 페이지(index.html:419-423)가 `r.json.status`·`r.json.items`·`p.children`을 직접 읽어 기존 응답으로는 렌더가 전면 실패했다. 계약 원본은 E2E이므로 백엔드를 맞췄고, E2E가 읽지 않는 필드(lastSyncedAt·parentId·objectType)는 계약 최소화 원칙(⑥과 동일)에 따라 응답에서 뺐다. `connectionId` 생략 허용은 E2E가 입력이 비면 파라미터 없이 호출하고 409를 "연결 필요"로 렌더하는 동작에 맞춘 것이다.

## 배포 메모

이미 배포된 DB가 있다면 enum 문자열 마이그레이션 필요:

    UPDATE notion_connection SET sync_status = 'IN_PROGRESS' WHERE sync_status = 'SYNCING';
    UPDATE notion_connection SET sync_status = 'COMPLETED'  WHERE sync_status = 'SYNCED';

로컬 MySQL에 `notion_connection` 행이 있으면 동일하게 적용한다.
