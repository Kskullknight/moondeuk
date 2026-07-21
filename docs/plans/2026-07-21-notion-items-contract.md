# 노션 목록 조회 E2E 계약 정렬(⑦) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `GET /api/connections/{id}/pages`(봉투 `{syncStatus, lastSyncedAt, pages[]}` + 평면 parentId)를 E2E 계약인 `GET /api/content/sources/notion/items?connectionId=<id>`(봉투 `{status, items[]}` + `children[]` 중첩 트리, enum `IN_PROGRESS`/`COMPLETED`)로 교체한다.

**Architecture:** 도메인(`NotionPage` 캐시, 2계층 평면 조회)은 그대로 두고 표현 계층에서 트리로 변환한다. `SyncStatus` enum 값은 도메인 전체에서 개명한다(와이어·DB 문자열이 같은 값이므로 DTO 매핑 이중화보다 단일 어휘가 낫다). `connectionId` 쿼리 파라미터는 생략 가능 — 단일 연결이면 그것을 쓰고, 없으면 409, 여러 개면 400 (ADR 0011).

**Tech Stack:** Spring Boot 4 / Spring Security 7 / JPA / MockMvc 통합 테스트(H2) / JUnit 5 + AssertJ

## Global Constraints

- **계약 원본은 E2E**: `src/test/resources/e2e/index.html`은 이 작업에서 수정하지 않는다. 백엔드가 왼쪽(E2E) 형태로 맞춘다.
- **응답 봉투**: `{"status": <NEVER_SYNCED|IN_PROGRESS|COMPLETED|FAILED>, "items": [{"id","title","children":[{"id","title"}]}]}`. `lastSyncedAt`·`parentId`·`objectType`은 응답에서 제거(E2E가 읽지 않음 — ⑥에서 쓴 계약 최소화 원칙과 동일).
- **테스트 스타일**: 한글 메서드명, `// given // when // then` 주석(예외 검증은 `// when & then`), `@Nested` 계층화, AssertJ.
- **시작 전 선행 커밋**: 워킹트리에 ⑥(연결 목록 슬림화) 변경분이 미커밋 상태다(`.gitignore`, `ConnectionResponse.java`, `ConnectionApiIntegrationTest.java`). 이 계획도 같은 통합 테스트 파일을 수정하므로, **Task 1 시작 전에 ⑥ 변경분을 먼저 커밋한다**.
- **검색·동기화 엔드포인트는 범위 밖**: `POST /api/connections/{id}/sync`, `GET /api/connections/{id}/pages/search`는 감사 목록의 별도 항목이므로 이 계획에서 건드리지 않는다.
- **변경 기록 문서 필수**: 완료 후 `docs/changes/2026-07-21-notion-items-contract.md`에 무엇을/어떻게/왜 3단 구성으로 기록.

---

### Task 1: SyncStatus enum 값 개명 (SYNCING→IN_PROGRESS, SYNCED→COMPLETED)

**Files:**
- Modify: `src/main/java/kr/moondeuk/api/connection/domain/SyncStatus.java`
- Modify: `src/main/java/kr/moondeuk/api/connection/domain/NotionConnection.java:80,84,105`
- Modify: `src/main/java/kr/moondeuk/api/connection/infrastructure/persistence/NotionConnectionJpaRepository.java:21,23,31`
- Modify: `src/main/java/kr/moondeuk/api/connection/application/SyncRecoveryRunner.java:11,24`
- Modify: `src/main/java/kr/moondeuk/api/connection/domain/repository/NotionConnectionRepository.java:18,21` (주석만)
- Test: `src/test/java/kr/moondeuk/api/connection/**` 5개 파일 (아래 목록)

**Interfaces:**
- Consumes: 없음 (첫 작업)
- Produces: `SyncStatus { NEVER_SYNCED, IN_PROGRESS, COMPLETED, FAILED }` — Task 2·3의 jsonPath 기대값 `"COMPLETED"`가 이 값에 의존한다. 메서드명(`startSync`, `completeSync`, `isSyncing`, `markSyncing`, `markAllSyncingAsFailed`)은 유지한다.

- [ ] **Step 1: 테스트의 기대값을 새 enum 값으로 바꾼다 (red 유도)**

다음 위치의 `SyncStatus.SYNCING` → `SyncStatus.IN_PROGRESS`, `SyncStatus.SYNCED` → `SyncStatus.COMPLETED`, jsonPath 문자열 `"SYNCED"` → `"COMPLETED"`, 그리고 한글 메서드명 속 `SYNCING`/`SYNCED` 표기도 함께 개명:

| 파일 | 위치 |
|---|---|
| `ConnectionApiIntegrationTest.java` | 122(메서드명), 148, 203, 212(메서드명), 225 |
| `NotionPageSyncServiceTest.java` | 56(메서드명), 64, 117, 135(메서드명), 151 |
| `NotionConnectionServiceTest.java` | 93 |
| `SyncRecoveryRunnerTest.java` | 25(메서드명) |
| `ConnectionPersistenceTest.java` | 91(메서드명), 101, 105(메서드명), 118(메서드명) |
| `NotionConnectionTest.java` | 59(메서드명), 67, 72(메서드명), 81 |

예: `assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.IN_PROGRESS);`

- [ ] **Step 2: 컴파일 실패 확인**

Run: `./gradlew compileTestJava`
Expected: FAIL — `cannot find symbol: variable IN_PROGRESS`

- [ ] **Step 3: 메인 코드 개명**

`SyncStatus.java` 전체 교체:

```java
package kr.moondeuk.api.connection.domain;

public enum SyncStatus {
    NEVER_SYNCED,
    IN_PROGRESS,
    COMPLETED,
    FAILED
}
```

`NotionConnection.java` — 세 곳:

```java
    public void startSync() {
        this.syncStatus = SyncStatus.IN_PROGRESS;
    }

    public void completeSync() {
        this.syncStatus = SyncStatus.COMPLETED;
        this.lastSyncedAt = Instant.now();
    }
```

```java
    public boolean isSyncing() {
        return syncStatus == SyncStatus.IN_PROGRESS;
    }
```

`NotionConnectionJpaRepository.java` — JPQL 두 쿼리의 `SyncStatus.SYNCING`(3곳)을 `SyncStatus.IN_PROGRESS`로:

```java
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE NotionConnection c
            SET c.syncStatus = kr.moondeuk.api.connection.domain.SyncStatus.IN_PROGRESS
            WHERE c.id = :connectionId
              AND c.syncStatus <> kr.moondeuk.api.connection.domain.SyncStatus.IN_PROGRESS
            """)
    int markSyncing(@Param("connectionId") String connectionId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE NotionConnection c
            SET c.syncStatus = kr.moondeuk.api.connection.domain.SyncStatus.FAILED
            WHERE c.syncStatus = kr.moondeuk.api.connection.domain.SyncStatus.IN_PROGRESS
            """)
    int markAllSyncingAsFailed();
```

`SyncRecoveryRunner.java` — 11행 주석의 `SYNCING`→`IN_PROGRESS`, 24행 로그:

```java
            log.warn("IN_PROGRESS 잔류 커넥션 {}건을 FAILED로 정리했습니다.", connections);
```

`NotionConnectionRepository.java` — 18·21행 주석의 `SYNCING`→`IN_PROGRESS`.

- [ ] **Step 4: 전체 테스트 green 확인**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL (177개 전부 PASS)

- [ ] **Step 5: Commit**

```bash
git add src/main/java/kr/moondeuk/api/connection src/test/java/kr/moondeuk/api/connection
git commit -m "refactor: rename SyncStatus values to IN_PROGRESS/COMPLETED per e2e contract"
```

---

### Task 2: 봉투+트리 응답과 새 경로 `GET /api/content/sources/notion/items`

**Files:**
- Create: `src/main/java/kr/moondeuk/api/connection/api/NotionItemController.java`
- Create: `src/main/java/kr/moondeuk/api/connection/api/dto/NotionItemListResponse.java`
- Create: `src/main/java/kr/moondeuk/api/connection/api/dto/NotionItemResponse.java`
- Delete: `src/main/java/kr/moondeuk/api/connection/api/dto/PageListResponse.java`
- Modify: `src/main/java/kr/moondeuk/api/connection/api/ConnectionController.java` (`pages()` 메서드와 `PageListResponse` import 제거 — 44~47행)
- Test: `src/test/java/kr/moondeuk/api/connection/api/ConnectionApiIntegrationTest.java`

**Interfaces:**
- Consumes: Task 1의 `SyncStatus.COMPLETED`; 기존 `NotionConnectionService.getPages(String memberId, String connectionId)` → `NotionPageListing(SyncStatus syncStatus, Instant lastSyncedAt, List<NotionPage> pages)` (시그니처 변경 없음)
- Produces: `NotionItemListResponse(SyncStatus status, List<NotionItemResponse> items)`, `NotionItemResponse(String id, String title, List<Child> children)`, `NotionItemResponse.Child(String id, String title)` — Task 3이 `NotionItemController.items(...)`의 `connectionId` 파라미터를 optional로 완화한다. `PageResponse`는 검색 응답(`PageSearchResponse`)이 계속 쓰므로 삭제하지 않는다.

- [ ] **Step 1: 통합 테스트를 새 계약으로 다시 쓴다 (failing)**

`ConnectionApiIntegrationTest.java`의 두 곳을 수정.

(a) `콜백과_연동_수립`의 관측점(146~148행)을 새 엔드포인트로:

```java
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.status").value("COMPLETED"));
```

(b) `페이지_목록과_재동기화` nested 클래스 전체 교체 (Task 1에서 메서드명이 이미 `COMPLETED` 표기로 바뀐 상태 기준):

```java
    @Nested
    class 페이지_목록과_재동기화 {

        @Test
        void 캐시된_페이지를_2계층_트리로_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-pages");
            String connectionId = connect(accessToken);

            // when & then - 손자(grandchild-1)는 빠지고 자식은 루트의 children으로 중첩된다
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.lastSyncedAt").doesNotExist())
                    .andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].id").value("root-1"))
                    .andExpect(jsonPath("$.items[0].title").value("루트 페이지"))
                    .andExpect(jsonPath("$.items[0].parentId").doesNotExist())
                    .andExpect(jsonPath("$.items[0].objectType").doesNotExist())
                    .andExpect(jsonPath("$.items[0].children.length()").value(1))
                    .andExpect(jsonPath("$.items[0].children[0].id").value("child-1"))
                    .andExpect(jsonPath("$.items[0].children[0].title").value("자식 페이지"));
        }

        @Test
        void 수동_재동기화는_202를_반환하고_다시_COMPLETED가_된다() throws Exception {
            // given
            String accessToken = login("sub-conn-resync");
            String connectionId = connect(accessToken);

            // when
            mockMvc.perform(post("/api/connections/" + connectionId + "/sync")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isAccepted());

            // then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.status").value("COMPLETED"));
        }

        @Test
        void 없는_커넥션이면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-404");

            // when & then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", "unknown-id")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_커넥션이면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-conn-owner");
            String connectionId = connect(ownerToken);
            String strangerToken = login("sub-conn-stranger");

            // when & then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isForbidden());
        }
    }
```

- [ ] **Step 2: red 확인**

Run: `./gradlew test --tests ConnectionApiIntegrationTest`
Expected: FAIL — 새 경로가 없어 404 또는 jsonPath 불일치 (콜백 테스트 포함 최소 5건 실패)

- [ ] **Step 3: 응답 DTO 2개 생성**

`NotionItemResponse.java`:

```java
package kr.moondeuk.api.connection.api.dto;

import kr.moondeuk.api.connection.domain.NotionPage;

import java.util.List;

// id는 노션 원본 id 문자열 — 앱이 이 id를 그대로 퀴즈 생성 API에 보낸다
public record NotionItemResponse(String id, String title, List<Child> children) {

    public record Child(String id, String title) {
    }

    public static NotionItemResponse of(NotionPage root, List<NotionPage> children) {
        return new NotionItemResponse(
                root.getNotionPageId(),
                root.getTitle(),
                children.stream()
                        .map(child -> new Child(child.getNotionPageId(), child.getTitle()))
                        .toList());
    }
}
```

`NotionItemListResponse.java`:

```java
package kr.moondeuk.api.connection.api.dto;

import kr.moondeuk.api.connection.application.dto.NotionPageListing;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.SyncStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

// E2E 계약의 봉투 {status, items} — 도메인의 2계층 평면 목록을 여기서 트리로 접는다
public record NotionItemListResponse(SyncStatus status, List<NotionItemResponse> items) {

    public static NotionItemListResponse from(NotionPageListing listing) {
        Map<String, List<NotionPage>> childrenByParent = listing.pages().stream()
                .filter(page -> !page.isRoot())
                .collect(Collectors.groupingBy(NotionPage::getParentId,
                        LinkedHashMap::new, Collectors.toList()));
        List<NotionItemResponse> items = listing.pages().stream()
                .filter(NotionPage::isRoot)
                .map(root -> NotionItemResponse.of(root,
                        childrenByParent.getOrDefault(root.getNotionPageId(), List.of())))
                .toList();
        return new NotionItemListResponse(listing.syncStatus(), items);
    }
}
```

- [ ] **Step 4: 새 컨트롤러 생성, 구 매핑 제거**

`NotionItemController.java`:

```java
package kr.moondeuk.api.connection.api;

import kr.moondeuk.api.connection.api.dto.NotionItemListResponse;
import kr.moondeuk.api.connection.application.NotionConnectionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// URL은 content 네임스페이스지만 구현은 connection 도메인이 소유한다 (노션 캐시가 여기 있으므로)
@RestController
@RequestMapping("/api/content/sources/notion/items")
@RequiredArgsConstructor
public class NotionItemController {

    private final NotionConnectionService connectionService;

    @GetMapping
    public NotionItemListResponse items(@AuthenticationPrincipal Jwt jwt,
                                        @RequestParam String connectionId) {
        return NotionItemListResponse.from(connectionService.getPages(jwt.getSubject(), connectionId));
    }
}
```

`ConnectionController.java`에서 `pages()` 메서드(44~47행)와 `PageListResponse` import 삭제. `PageListResponse.java` 파일 삭제:

```bash
rm src/main/java/kr/moondeuk/api/connection/api/dto/PageListResponse.java
```

- [ ] **Step 5: green 확인**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL

- [ ] **Step 6: Commit**

```bash
git add src/main/java/kr/moondeuk/api/connection src/test/java/kr/moondeuk/api/connection
git commit -m "feat: replace pages endpoint with e2e-contract items envelope and nested tree"
```

---

### Task 3: connectionId 생략 시 단일 연결 해석 (없으면 409, 다중이면 400)

**Files:**
- Create: `src/main/java/kr/moondeuk/api/connection/exception/ConnectionRequiredException.java`
- Modify: `src/main/java/kr/moondeuk/api/connection/application/NotionConnectionService.java` (`getPages` 분기 + `findSole` 추가)
- Modify: `src/main/java/kr/moondeuk/api/shared/exception/GlobalExceptionHandler.java:41` (409 핸들러에 추가)
- Modify: `src/main/java/kr/moondeuk/api/connection/api/NotionItemController.java` (`required = false`)
- Test: `src/test/java/kr/moondeuk/api/connection/application/NotionConnectionServiceTest.java`
- Test: `src/test/java/kr/moondeuk/api/connection/api/ConnectionApiIntegrationTest.java`

**Interfaces:**
- Consumes: Task 2의 `NotionItemController`, 기존 `NotionConnectionRepository.findAllByMemberId(String)`
- Produces: `getPages(String memberId, String connectionId)`에서 `connectionId`가 `null` 허용으로 의미 확장(시그니처 동일); `ConnectionRequiredException`(기본 생성자, 409 매핑)

- [ ] **Step 1: 서비스 단위 테스트 3건 추가 (failing)**

`NotionConnectionServiceTest.java`의 `페이지_목록_조회` nested 클래스 끝에 추가:

```java
        @Test
        void connectionId_없이_조회하면_단일_연결을_사용한다() {
            // given
            NotionConnection connection = activeConnection();
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "root-1", null, NotionObjectType.PAGE, "루트")));

            // when
            NotionPageListing listing = connectionService.getPages("member-1", null);

            // then
            assertThat(listing.pages()).hasSize(1);
        }

        @Test
        void connectionId_없이_조회할_때_연결이_없으면_ConnectionRequiredException을_던진다() {
            // when & then
            assertThatThrownBy(() -> connectionService.getPages("member-1", null))
                    .isInstanceOf(ConnectionRequiredException.class);
        }

        @Test
        void connectionId_없이_조회할_때_연결이_여러_개면_IllegalArgumentException을_던진다() {
            // given
            activeConnection();
            connectionRepository.save(
                    NotionConnection.connect("member-1", "ws-2", "두 번째", "bot-2", "token-2"));

            // when & then
            assertThatThrownBy(() -> connectionService.getPages("member-1", null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
```

import 추가: `import kr.moondeuk.api.connection.exception.ConnectionRequiredException;`

- [ ] **Step 2: 통합 테스트 3건 추가 (failing)**

`ConnectionApiIntegrationTest.java`의 `페이지_목록과_재동기화` nested 클래스 끝에 추가:

```java
        @Test
        void connectionId_없이_조회하면_단일_연결을_사용한다() throws Exception {
            // given
            String accessToken = login("sub-conn-sole");
            connect(accessToken);

            // when & then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"));
        }

        @Test
        void connectionId_없이_조회할_때_연결이_없으면_409를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-none");

            // when & then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isConflict());
        }

        @Test
        void connectionId_없이_조회할_때_연결이_여러_개면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-multi");
            connect(accessToken);
            NOTION.enqueueError("/v1/oauth/token", 200, """
                    {
                      "access_token": "notion-token-2",
                      "workspace_id": "ws-int-2",
                      "workspace_name": "두 번째 워크스페이스",
                      "bot_id": "bot-int-2"
                    }
                    """);
            connect(accessToken);

            // when & then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isBadRequest());
        }
```

(`enqueueError`는 이름과 달리 임의 상태코드 응답 큐잉이다 — 200 큐잉으로 두 번째 워크스페이스 토큰 교환을 흉내낸다. 커넥션 유일성이 `(member_id, workspace_id)`이므로 workspace_id가 달라야 두 번째 커넥션이 생긴다.)

- [ ] **Step 3: red 확인**

Run: `./gradlew test --tests NotionConnectionServiceTest --tests ConnectionApiIntegrationTest`
Expected: FAIL — `ConnectionRequiredException` 컴파일 에러부터 발생

- [ ] **Step 4: 구현**

`ConnectionRequiredException.java`:

```java
package kr.moondeuk.api.connection.exception;

public class ConnectionRequiredException extends RuntimeException {

    public ConnectionRequiredException() {
        super("노션 연결이 없습니다. 먼저 워크스페이스를 연결하세요.");
    }
}
```

`NotionConnectionService.java` — `getPages` 교체 + `findSole` 추가:

```java
    // 캐시 조회는 REVOKED여도 허용한다. connectionId가 null이면 단일 연결로 해석한다 (ADR 0011).
    public NotionPageListing getPages(String memberId, String connectionId) {
        NotionConnection connection = connectionId != null
                ? findOwned(memberId, connectionId)
                : findSole(memberId);
        List<NotionPage> all = pageRepository.findAllByConnectionId(connection.getId());

        Set<String> rootIds = all.stream()
                .filter(NotionPage::isRoot)
                .map(NotionPage::getNotionPageId)
                .collect(Collectors.toSet());
        List<NotionPage> twoLevels = all.stream()
                .filter(page -> page.isRoot() || rootIds.contains(page.getParentId()))
                .toList();

        return new NotionPageListing(connection.getSyncStatus(), connection.getLastSyncedAt(), twoLevels);
    }

    private NotionConnection findSole(String memberId) {
        List<NotionConnection> connections = connectionRepository.findAllByMemberId(memberId);
        if (connections.isEmpty()) {
            throw new ConnectionRequiredException();
        }
        if (connections.size() > 1) {
            throw new IllegalArgumentException("연결된 워크스페이스가 여러 개입니다 — connectionId를 지정하세요.");
        }
        return connections.get(0);
    }
```

(주의: 기존 코드는 `pageRepository.findAllByConnectionId(connectionId)` 파라미터를 그대로 썼다 — null 허용이 되면서 `connection.getId()`로 바꿔야 한다.)

import 추가: `import kr.moondeuk.api.connection.exception.ConnectionRequiredException;`

`GlobalExceptionHandler.java` — 409 핸들러에 추가:

```java
    @ExceptionHandler({ConnectionSyncInProgressException.class, ConnectionRevokedException.class,
            ConnectionRequiredException.class})
    public ProblemDetail handleConflict(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }
```

import 추가: `import kr.moondeuk.api.connection.exception.ConnectionRequiredException;`

`NotionItemController.java` — 파라미터 완화:

```java
    @GetMapping
    public NotionItemListResponse items(@AuthenticationPrincipal Jwt jwt,
                                        @RequestParam(required = false) String connectionId) {
        return NotionItemListResponse.from(connectionService.getPages(jwt.getSubject(), connectionId));
    }
```

- [ ] **Step 5: green 확인**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL

- [ ] **Step 6: Commit**

```bash
git add src/main/java/kr/moondeuk/api src/test/java/kr/moondeuk/api
git commit -m "feat: resolve sole connection when connectionId is omitted (409 none, 400 multiple)"
```

---

### Task 4: 변경 기록 문서 + 배포 마이그레이션 노트

**Files:**
- Create: `docs/changes/2026-07-21-notion-items-contract.md`

**Interfaces:**
- Consumes: Task 1~3의 결과 전부
- Produces: 없음 (기록)

- [ ] **Step 1: 변경 기록 작성**

`docs/changes/2026-07-21-notion-items-contract.md`:

```markdown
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

도메인(`NotionPage` 캐시, 서비스의 2계층 평면 조회)은 그대로 두고 `NotionItemListResponse.from()`에서 parentId 기준으로 children을 접었다. enum은 와이어와 DB가 같은 문자열을 쓰므로 DTO 매핑 이중화 대신 값 자체를 개명했다. URL은 content 네임스페이스지만 컨트롤러는 connection 패키지에 뒀다(노션 캐시 소유 도메인).

## 왜

E2E 계약 감사 ⑦: E2E 페이지(index.html:419-423)가 `r.json.status`·`r.json.items`·`p.children`을 직접 읽어 기존 응답으로는 렌더가 전면 실패했다. 계약 원본은 E2E이므로 백엔드를 맞췄고, E2E가 읽지 않는 필드(lastSyncedAt·parentId·objectType)는 계약 최소화 원칙(⑥과 동일)에 따라 응답에서 뺐다.

## 배포 메모

이미 배포된 DB가 있다면 enum 문자열 마이그레이션 필요:

    UPDATE notion_connection SET sync_status = 'IN_PROGRESS' WHERE sync_status = 'SYNCING';
    UPDATE notion_connection SET sync_status = 'COMPLETED'  WHERE sync_status = 'SYNCED';

로컬 MySQL에 `notion_connection` 행이 있으면 동일하게 적용한다.
```

- [ ] **Step 2: 최종 전체 테스트**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add docs/changes/2026-07-21-notion-items-contract.md
git commit -m "docs: record notion items contract alignment"
```
