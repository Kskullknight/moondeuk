# 서버 검색 응답 슬림화 (id·title·icon)

## 무엇을

`GET /api/connections/{connectionId}/pages/search?query=X`의 응답 원소를 `id`, `title`, `icon` 세 필드로 슬림화했다. `parentId`·`objectType`을 제거하고 노션 이모지 `icon`(없으면 null)을 추가했다. 경로와 봉투(`{pages:[...]}`)는 백엔드 기존 형태를 유지하고, E2E 페이지가 백엔드 계약에 맞추도록 고쳤다.

- `connection/infrastructure/notion/NotionPageNode.java` — `icon` 컴포넌트 추가
- `connection/infrastructure/notion/RestClientNotionApiClient.java` — search 결과의 최상위 `icon`에서 `emojiIcon()` 추출 (page·data_source 분기 모두)
- `connection/api/dto/PageResponse.java` — `(id, title, icon)`으로 축소, 미사용 `from(NotionPage)` 오버로드 제거
- 테스트 3종 갱신 + `src/test/resources/e2e/index.html` 검색 섹션 교정

## 어떻게

- icon 규칙: 노션 search 결과의 `icon.type == "emoji"`일 때만 `emoji` 문자열, 그 외(external/file/custom_emoji/없음)는 null. E2E는 null이면 "📄"로 폴백 렌더한다.
- `NotionPageNode`에 icon을 실었지만 캐시 동기화 경로(NotionPage 엔티티)에는 저장하지 않는다 — 검색 응답 전용.
- E2E `runSearch()`: 호출 URL을 `/api/content/sources/notion/items/search?query&connectionId`에서 `/api/connections/{connectionId}/pages/search?query`로 교정. connectionId는 선택값 → 목록 첫 연결 폴백, 없으면 에러 배지 (경로 변수라 생략 불가). 응답 파싱은 `Array.isArray(r.json)` → `r.json.pages`. `lastEditedTime` 표시는 제공하지 않으므로 제거.
- 통합 테스트: FakeNotionServer의 root-1에 emoji icon을 추가하고 `$.pages[0]` 스키마(id·title·icon, parentId·objectType 부재)와 icon 없는 원소의 null을 단언. 클라이언트 단위 테스트는 emoji → 문자열, external → null 파싱을 검증.

## 왜

E2E 계약 감사 항목 ⑧에서 검색 응답이 어긋나 E2E가 즉시 실패했다(평면 배열 기대 vs `{pages:[...]}`, 원소 필드 상이). 클라이언트가 검색 결과에서 실제로 쓰는 값은 페이지 식별자·제목·아이콘뿐이므로 계약을 그 세 필드로 최소화했고, 경로·봉투는 이미 배포된 백엔드 형태를 기준으로 삼아 E2E를 맞추는 쪽을 택했다(사용자 결정).
