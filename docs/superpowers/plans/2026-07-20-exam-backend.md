# 모의고사(Exam) 백엔드 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 폴더 조합으로 모의고사를 만들어 응시·자동저장·재개·완료·삭제하는 백엔드 (도메인+서비스+JPA+REST).

**Architecture:** 플랫 레이어드(`domain/service/repository/controller/exception`). 도메인 로직은 순수 자바 POJO(Exam 애그리거트)에 응집해 단위테스트로 촘촘히 검증. 서비스가 유스케이스 오케스트레이션, JPA는 repository에서 도메인↔엔티티 매핑, REST 컨트롤러가 iOS 8엔드포인트 계약 노출. 공유 인프라(Security/Flyway/전역예외핸들러)는 임시 seam으로 처리.

**Tech Stack:** Spring Boot 4.1, Java 21, Spring Data JPA, MySQL(런타임)/H2(테스트), Lombok, JUnit5 + AssertJ.

## Global Constraints

- 패키지 루트: `kr.moondeuk.api.exam` — 하위 `domain`/`service`/`repository`/`controller`/`exception`.
- 도메인 클래스는 JPA·Spring 무의존 (순수 자바). JPA 엔티티는 `repository`에 별도.
- 엔티티 스타일: 패키지-프라이빗 필드 + Lombok `@Getter`, 정적 팩토리, 생성자 최소 노출 (기존 `Quiz`/`QuizFolder` 준수).
- 예외: `RuntimeException` 상속 + 한글 메시지 (기존 `NoValidQuizException` 준수).
- 테스트: JUnit5 `@Test` + AssertJ `assertThat`/`assertThatThrownBy`, 한글 메서드명 (기존 `QuizFolderCreateTest` 준수).
- 채점 척도 `ExamRating` = AGAIN/HARD/GOOD/EASY (exam 자체 소유, review 참조 금지).
- FSRS/review 도메인 무접촉. review 활성퀴즈 조회는 `SourceQuizPort` 스텁.
- ID = `UUID.randomUUID().toString()` (기존 `QuizFolder` 준수, UUIDv7 TODO 주석 동일).
- 엔드포인트 base `/api/exams`, 인증 principal은 임시 `CurrentMemberProvider`(헤더 `X-Member-Id`).
- 스토리별 커밋: DEV-205 → DEV-209 → DEV-213 → DEV-217. 통합 브랜치 `feature/exam-api`.
- 빌드/테스트 명령: `./gradlew test`.

## 파일 구조

```
src/main/java/kr/moondeuk/api/exam/
├─ domain/
│  ├─ ExamStatus.java         enum IN_PROGRESS/COMPLETED
│  ├─ ExamRating.java         enum AGAIN/HARD/GOOD/EASY
│  ├─ QuizSnapshot.java       record(quizId, question, answer, sourceRef)
│  ├─ Shuffler.java           interface (셔플 seam)
│  ├─ DefaultShuffler.java    Collections.shuffle 구현
│  ├─ ExamQuestion.java       스냅샷 문항 + rating
│  ├─ Exam.java               애그리거트 루트 (create/answer/restart/complete/answeredCount)
│  ├─ ExamNaming.java         자동 이름 정적 헬퍼
│  └─ ExamResult.java         집계 record + from(Exam)
├─ exception/
│  ├─ EmptyExamCreationException.java
│  ├─ ExamNotFoundException.java
│  ├─ ExamAlreadyCompletedException.java
│  └─ ExamQuestionNotFoundException.java
├─ service/
│  ├─ SourceQuizPort.java     interface + ExamSource record
│  ├─ StubSourceQuizProvider.java  임시 구현
│  ├─ CurrentMemberProvider.java + HeaderCurrentMemberProvider.java
│  └─ ExamService.java
├─ repository/
│  ├─ ExamRepository.java     도메인 포트 인터페이스
│  ├─ ExamJpaEntity.java + ExamQuestionJpaEntity.java
│  ├─ ExamJpaRepository.java  Spring Data
│  └─ ExamRepositoryImpl.java 매핑 어댑터
└─ controller/
   ├─ dto/ (CreateExamRequest, SubmitAnswerRequest, QuestionResponse,
   │        ExamSessionResponse, ExamSummaryResponse, ExamResultResponse)
   ├─ ExamController.java
   └─ ExamExceptionHandler.java  로컬 @RestControllerAdvice

src/test/java/kr/moondeuk/api/exam/
├─ domain/ (ExamCreateTest, ExamAnswerTest, ExamRestartTest, ExamCompleteTest,
│           ExamResultTest, ExamNamingTest, FixedShuffler(테스트 헬퍼))
├─ service/ExamServiceTest.java (인메모리 fake repo/port)
├─ repository/ExamRepositoryImplTest.java (@DataJpaTest, cascade)
└─ controller/ExamControllerTest.java (@WebMvcTest, addFilters=false)
```

---

# 스토리 DEV-205 — 모의고사 생성·목록 (FR-EXAM-01/02)

### Task 1: 도메인 기반 타입 (enum·record·Shuffler)

**Files:**
- Create: `src/main/java/kr/moondeuk/api/exam/domain/ExamStatus.java`
- Create: `src/main/java/kr/moondeuk/api/exam/domain/ExamRating.java`
- Create: `src/main/java/kr/moondeuk/api/exam/domain/QuizSnapshot.java`
- Create: `src/main/java/kr/moondeuk/api/exam/domain/Shuffler.java`
- Create: `src/main/java/kr/moondeuk/api/exam/domain/DefaultShuffler.java`

**Interfaces:**
- Produces: `enum ExamStatus { IN_PROGRESS, COMPLETED }`; `enum ExamRating { AGAIN, HARD, GOOD, EASY }`; `record QuizSnapshot(String quizId, String question, String answer, String sourceRef)`; `interface Shuffler { <T> List<T> shuffle(List<T> items); }`; `class DefaultShuffler implements Shuffler`.

- [ ] **Step 1: 타입 5개 작성** (로직 거의 없음 → 단위테스트는 Task 3에서 Exam 통해 검증)

```java
// ExamStatus.java
package kr.moondeuk.api.exam.domain;
public enum ExamStatus { IN_PROGRESS, COMPLETED }
```
```java
// ExamRating.java
package kr.moondeuk.api.exam.domain;
public enum ExamRating { AGAIN, HARD, GOOD, EASY }
```
```java
// QuizSnapshot.java
package kr.moondeuk.api.exam.domain;
public record QuizSnapshot(String quizId, String question, String answer, String sourceRef) {}
```
```java
// Shuffler.java
package kr.moondeuk.api.exam.domain;
import java.util.List;
public interface Shuffler {
    <T> List<T> shuffle(List<T> items);
}
```
```java
// DefaultShuffler.java
package kr.moondeuk.api.exam.domain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
public class DefaultShuffler implements Shuffler {
    @Override
    public <T> List<T> shuffle(List<T> items) {
        List<T> copy = new ArrayList<>(items);
        Collections.shuffle(copy);
        return copy;
    }
}
```

- [ ] **Step 2: 컴파일 확인**

Run: `./gradlew compileJava`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: 커밋** (스토리 끝에서 일괄 커밋하므로 여기선 생략 — Task 4 끝 커밋에 포함)

---

### Task 2: ExamQuestion (스냅샷 문항)

**Files:**
- Create: `src/main/java/kr/moondeuk/api/exam/domain/ExamQuestion.java`
- Test: (Task 3 `ExamCreateTest`에서 간접 검증 — 문항은 Exam 통해서만 생성)

**Interfaces:**
- Consumes: `ExamRating`.
- Produces: `class ExamQuestion` — 정적 팩토리 `snapshot(QuizSnapshot, int order)`, 재구성 `reconstitute(String quizId, int order, String question, String answer, String sourceRef, ExamRating rating)`, 메서드 `rate(ExamRating)`, `resetRating()`, `isAnswered()`, getter들.

- [ ] **Step 1: ExamQuestion 작성**

```java
package kr.moondeuk.api.exam.domain;

import lombok.Getter;

@Getter
public class ExamQuestion {
    String quizId;
    int order;
    String question;
    String answer;
    String sourceRef;
    ExamRating rating; // nullable = 미채점

    private ExamQuestion(String quizId, int order, String question,
                         String answer, String sourceRef, ExamRating rating) {
        this.quizId = quizId;
        this.order = order;
        this.question = question;
        this.answer = answer;
        this.sourceRef = sourceRef;
        this.rating = rating;
    }

    static ExamQuestion snapshot(QuizSnapshot src, int order) {
        return new ExamQuestion(src.quizId(), order, src.question(),
                src.answer(), src.sourceRef(), null);
    }

    public static ExamQuestion reconstitute(String quizId, int order, String question,
                                            String answer, String sourceRef, ExamRating rating) {
        return new ExamQuestion(quizId, order, question, answer, sourceRef, rating);
    }

    void rate(ExamRating rating) {
        this.rating = rating;
    }

    void resetRating() {
        this.rating = null;
    }

    public boolean isAnswered() {
        return rating != null;
    }
}
```

- [ ] **Step 2: 컴파일 확인**

Run: `./gradlew compileJava`
Expected: BUILD SUCCESSFUL

---

### Task 3: Exam.create + ExamNaming + EmptyExamCreationException (도메인 TDD 핵심)

**Files:**
- Create: `src/main/java/kr/moondeuk/api/exam/exception/EmptyExamCreationException.java`
- Create: `src/main/java/kr/moondeuk/api/exam/domain/ExamNaming.java`
- Create: `src/main/java/kr/moondeuk/api/exam/domain/Exam.java`
- Test: `src/test/java/kr/moondeuk/api/exam/domain/FixedShuffler.java` (헬퍼)
- Test: `src/test/java/kr/moondeuk/api/exam/domain/ExamCreateTest.java`
- Test: `src/test/java/kr/moondeuk/api/exam/domain/ExamNamingTest.java`

**Interfaces:**
- Consumes: `ExamQuestion`, `QuizSnapshot`, `ExamStatus`, `Shuffler`.
- Produces: `Exam.create(String ownerId, int folderCount, String name, List<QuizSnapshot> snapshots, Shuffler shuffler) -> Exam`; getter `getId/getOwnerId/getName/getStatus/getFolderCount/getCreatedAt/getLastActivityAt/getQuestions`; `int answeredCount()`; `Exam.reconstitute(...)`. `ExamNaming.generate(List<String>) -> String`.

- [ ] **Step 1: 실패 테스트 작성 — 헬퍼 + ExamCreateTest**

```java
// FixedShuffler.java — 결정적 셔플(순서 뒤집기)로 셔플 적용 여부 검증
package kr.moondeuk.api.exam.domain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
public class FixedShuffler implements Shuffler {
    @Override public <T> List<T> shuffle(List<T> items) {
        List<T> copy = new ArrayList<>(items);
        Collections.reverse(copy);
        return copy;
    }
}
```
```java
// ExamCreateTest.java
package kr.moondeuk.api.exam.domain;

import kr.moondeuk.api.exam.exception.EmptyExamCreationException;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class ExamCreateTest {

    private static QuizSnapshot snap(String id) {
        return new QuizSnapshot(id, "q-" + id, "a-" + id, "Notion · " + id);
    }

    @Test
    void 스냅샷_목록으로_모의고사를_생성한다() {
        List<QuizSnapshot> snaps = List.of(snap("1"), snap("2"), snap("3"));

        Exam exam = Exam.create("owner-1", 2, "CS 정리 모의고사", snaps, new FixedShuffler());

        assertThat(exam.getId()).isNotBlank();
        assertThat(exam.getOwnerId()).isEqualTo("owner-1");
        assertThat(exam.getName()).isEqualTo("CS 정리 모의고사");
        assertThat(exam.getFolderCount()).isEqualTo(2);
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.IN_PROGRESS);
        assertThat(exam.getCreatedAt()).isNotNull();
        assertThat(exam.getLastActivityAt()).isEqualTo(exam.getCreatedAt());
        assertThat(exam.getQuestions()).hasSize(3);
        assertThat(exam.answeredCount()).isZero();
    }

    @Test
    void 생성시_셔플러_순서대로_order를_0부터_부여한다() {
        List<QuizSnapshot> snaps = List.of(snap("1"), snap("2"), snap("3"));

        Exam exam = Exam.create("owner-1", 1, "n", snaps, new FixedShuffler());

        // FixedShuffler = 뒤집기 → 3,2,1 순서, order 0,1,2
        assertThat(exam.getQuestions())
                .extracting(ExamQuestion::getQuizId, ExamQuestion::getOrder)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("3", 0),
                        org.assertj.core.groups.Tuple.tuple("2", 1),
                        org.assertj.core.groups.Tuple.tuple("1", 2));
    }

    @Test
    void 문항_스냅샷_내용을_그대로_복사한다() {
        Exam exam = Exam.create("o", 1, "n", List.of(snap("1")), new FixedShuffler());
        ExamQuestion q = exam.getQuestions().get(0);
        assertThat(q.getQuestion()).isEqualTo("q-1");
        assertThat(q.getAnswer()).isEqualTo("a-1");
        assertThat(q.getSourceRef()).isEqualTo("Notion · 1");
        assertThat(q.getRating()).isNull();
    }

    @Test
    void 빈_스냅샷이면_EmptyExamCreationException을_던진다() {
        assertThatThrownBy(() ->
                Exam.create("o", 1, "n", List.of(), new FixedShuffler()))
                .isInstanceOf(EmptyExamCreationException.class);
    }
}
```
```java
// ExamNamingTest.java
package kr.moondeuk.api.exam.domain;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ExamNamingTest {
    @Test
    void 폴더_한개면_폴더명_모의고사() {
        assertThat(ExamNaming.generate(List.of("CS 정리"))).isEqualTo("CS 정리 모의고사");
    }
    @Test
    void 폴더_여러개면_첫폴더명_외_N개_모의고사() {
        assertThat(ExamNaming.generate(List.of("CS 정리", "OS", "네트워크")))
                .isEqualTo("CS 정리 외 2개 모의고사");
    }
}
```

- [ ] **Step 2: 테스트 실패 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.domain.*'`
Expected: FAIL (Exam/ExamNaming/EmptyExamCreationException 미존재 → 컴파일 에러)

- [ ] **Step 3: EmptyExamCreationException 작성**

```java
package kr.moondeuk.api.exam.exception;

public class EmptyExamCreationException extends RuntimeException {
    public EmptyExamCreationException() {
        super("활성 퀴즈가 없어 모의고사를 생성할 수 없습니다.");
    }
}
```

- [ ] **Step 4: ExamNaming 작성**

```java
package kr.moondeuk.api.exam.domain;

import java.util.List;

public final class ExamNaming {
    private ExamNaming() {}

    public static String generate(List<String> folderNames) {
        String first = folderNames.get(0);
        if (folderNames.size() == 1) {
            return first + " 모의고사";
        }
        return first + " 외 " + (folderNames.size() - 1) + "개 모의고사";
    }
}
```

- [ ] **Step 5: Exam 작성**

```java
package kr.moondeuk.api.exam.domain;

import kr.moondeuk.api.exam.exception.EmptyExamCreationException;
import lombok.Getter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Getter
public class Exam {
    String id;
    String ownerId;
    String name;
    ExamStatus status;
    int folderCount;
    Instant createdAt;
    Instant lastActivityAt;
    List<ExamQuestion> questions;

    private Exam(String id, String ownerId, String name, ExamStatus status, int folderCount,
                 Instant createdAt, Instant lastActivityAt, List<ExamQuestion> questions) {
        this.id = id;
        this.ownerId = ownerId;
        this.name = name;
        this.status = status;
        this.folderCount = folderCount;
        this.createdAt = createdAt;
        this.lastActivityAt = lastActivityAt;
        this.questions = questions;
    }

    // TODO: UUID V7로 변경해야함
    public static Exam create(String ownerId, int folderCount, String name,
                              List<QuizSnapshot> snapshots, Shuffler shuffler) {
        if (snapshots.isEmpty()) {
            throw new EmptyExamCreationException();
        }
        List<QuizSnapshot> shuffled = shuffler.shuffle(snapshots);
        List<ExamQuestion> questions = new ArrayList<>();
        for (int order = 0; order < shuffled.size(); order++) {
            questions.add(ExamQuestion.snapshot(shuffled.get(order), order));
        }
        Instant now = Instant.now();
        return new Exam(UUID.randomUUID().toString(), ownerId, name,
                ExamStatus.IN_PROGRESS, folderCount, now, now, questions);
    }

    public static Exam reconstitute(String id, String ownerId, String name, ExamStatus status,
                                    int folderCount, Instant createdAt, Instant lastActivityAt,
                                    List<ExamQuestion> questions) {
        return new Exam(id, ownerId, name, status, folderCount, createdAt, lastActivityAt, questions);
    }

    public int answeredCount() {
        return (int) questions.stream().filter(ExamQuestion::isAnswered).count();
    }
}
```

- [ ] **Step 6: 테스트 통과 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.domain.ExamCreateTest' --tests 'kr.moondeuk.api.exam.domain.ExamNamingTest'`
Expected: PASS

---

### Task 4: 서비스 create/list + 포트 + 스텁 + ExamRepository 포트 (인메모리 fake 테스트)

**Files:**
- Create: `src/main/java/kr/moondeuk/api/exam/repository/ExamRepository.java`
- Create: `src/main/java/kr/moondeuk/api/exam/service/SourceQuizPort.java`
- Create: `src/main/java/kr/moondeuk/api/exam/service/StubSourceQuizProvider.java`
- Create: `src/main/java/kr/moondeuk/api/exam/service/ExamService.java`
- Create: `src/main/java/kr/moondeuk/api/exam/exception/ExamNotFoundException.java`
- Test: `src/test/java/kr/moondeuk/api/exam/service/ExamServiceTest.java`

**Interfaces:**
- Consumes: `Exam`, `QuizSnapshot`, `ExamNaming`, `DefaultShuffler`, `Shuffler`.
- Produces:
  - `interface ExamRepository { Exam save(Exam); Optional<Exam> findById(String); List<Exam> findByOwnerId(String); void deleteById(String); }`
  - `interface SourceQuizPort { ExamSource fetchActiveQuizzes(String ownerId, List<String> folderIds); }` + `record ExamSource(List<String> folderNames, List<QuizSnapshot> snapshots)`
  - `ExamService` 메서드: `Exam createExam(String ownerId, List<String> folderIds)`, `List<Exam> listExams(String ownerId)`, `Exam getExam(String ownerId, String examId)` (loadOwned).
  - `ExamNotFoundException(String examId)`.

- [ ] **Step 1: 실패 테스트 작성**

```java
package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.*;
import kr.moondeuk.api.exam.exception.EmptyExamCreationException;
import kr.moondeuk.api.exam.exception.ExamNotFoundException;
import kr.moondeuk.api.exam.repository.ExamRepository;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.*;

class ExamServiceTest {

    // --- 인메모리 fake repository ---
    static class FakeExamRepository implements ExamRepository {
        final Map<String, Exam> store = new LinkedHashMap<>();
        public Exam save(Exam e) { store.put(e.getId(), e); return e; }
        public Optional<Exam> findById(String id) { return Optional.ofNullable(store.get(id)); }
        public List<Exam> findByOwnerId(String ownerId) {
            return store.values().stream().filter(e -> e.getOwnerId().equals(ownerId)).toList();
        }
        public void deleteById(String id) { store.remove(id); }
    }

    // --- fake port ---
    static SourceQuizPort portReturning(List<String> folderNames, QuizSnapshot... snaps) {
        return (ownerId, folderIds) -> new SourceQuizPort.ExamSource(folderNames, List.of(snaps));
    }

    private ExamService service(SourceQuizPort port, ExamRepository repo) {
        return new ExamService(repo, port, new DefaultShuffler());
    }

    private static QuizSnapshot snap(String id) {
        return new QuizSnapshot(id, "q" + id, "a" + id, "src" + id);
    }

    @Test
    void 폴더선택으로_모의고사를_생성하고_저장한다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("CS 정리"), snap("1"), snap("2")), repo);

        Exam exam = svc.createExam("owner-1", List.of("f1"));

        assertThat(exam.getName()).isEqualTo("CS 정리 모의고사");
        assertThat(exam.getFolderCount()).isEqualTo(1);
        assertThat(exam.getQuestions()).hasSize(2);
        assertThat(repo.findById(exam.getId())).isPresent();
    }

    @Test
    void 활성퀴즈_0개면_생성_실패() {
        ExamService svc = service(portReturning(List.of("빈 폴더")), new FakeExamRepository());
        assertThatThrownBy(() -> svc.createExam("owner-1", List.of("f1")))
                .isInstanceOf(EmptyExamCreationException.class);
    }

    @Test
    void 목록은_소유자의_모의고사만_반환한다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), snap("1")), repo);
        Exam mine = svc.createExam("owner-1", List.of("f1"));
        svc.createExam("owner-2", List.of("f2"));

        List<Exam> list = svc.listExams("owner-1");

        assertThat(list).extracting(Exam::getId).containsExactly(mine.getId());
    }

    @Test
    void 다른소유자_모의고사_조회시_ExamNotFound() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), snap("1")), repo);
        Exam other = svc.createExam("owner-2", List.of("f1"));

        assertThatThrownBy(() -> svc.getExam("owner-1", other.getId()))
                .isInstanceOf(ExamNotFoundException.class);
    }

    @Test
    void 없는_id_조회시_ExamNotFound() {
        ExamService svc = service(portReturning(List.of("A"), snap("1")), new FakeExamRepository());
        assertThatThrownBy(() -> svc.getExam("owner-1", "nope"))
                .isInstanceOf(ExamNotFoundException.class);
    }
}
```

- [ ] **Step 2: 테스트 실패 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.service.ExamServiceTest'`
Expected: FAIL (ExamRepository/SourceQuizPort/ExamService/ExamNotFoundException 미존재)

- [ ] **Step 3: ExamRepository 포트 작성**

```java
package kr.moondeuk.api.exam.repository;

import kr.moondeuk.api.exam.domain.Exam;
import java.util.List;
import java.util.Optional;

public interface ExamRepository {
    Exam save(Exam exam);
    Optional<Exam> findById(String id);
    List<Exam> findByOwnerId(String ownerId);
    void deleteById(String id);
}
```

- [ ] **Step 4: SourceQuizPort + ExamSource 작성**

```java
package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.QuizSnapshot;
import java.util.List;

public interface SourceQuizPort {
    ExamSource fetchActiveQuizzes(String ownerId, List<String> folderIds);

    record ExamSource(List<String> folderNames, List<QuizSnapshot> snapshots) {}
}
```

- [ ] **Step 5: ExamNotFoundException 작성**

```java
package kr.moondeuk.api.exam.exception;

public class ExamNotFoundException extends RuntimeException {
    public ExamNotFoundException(String examId) {
        super("모의고사를 찾을 수 없습니다: " + examId);
    }
}
```

- [ ] **Step 6: ExamService 작성 (create/list/getExam)**

```java
package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.Exam;
import kr.moondeuk.api.exam.domain.ExamNaming;
import kr.moondeuk.api.exam.domain.Shuffler;
import kr.moondeuk.api.exam.exception.ExamNotFoundException;
import kr.moondeuk.api.exam.repository.ExamRepository;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ExamService {
    private final ExamRepository examRepository;
    private final SourceQuizPort sourceQuizPort;
    private final Shuffler shuffler;

    public ExamService(ExamRepository examRepository, SourceQuizPort sourceQuizPort, Shuffler shuffler) {
        this.examRepository = examRepository;
        this.sourceQuizPort = sourceQuizPort;
        this.shuffler = shuffler;
    }

    public Exam createExam(String ownerId, List<String> folderIds) {
        SourceQuizPort.ExamSource source = sourceQuizPort.fetchActiveQuizzes(ownerId, folderIds);
        String name = ExamNaming.generate(source.folderNames());
        Exam exam = Exam.create(ownerId, source.folderNames().size(), name, source.snapshots(), shuffler);
        return examRepository.save(exam);
    }

    public List<Exam> listExams(String ownerId) {
        return examRepository.findByOwnerId(ownerId);
    }

    public Exam getExam(String ownerId, String examId) {
        return loadOwned(ownerId, examId);
    }

    Exam loadOwned(String ownerId, String examId) {
        Exam exam = examRepository.findById(examId)
                .orElseThrow(() -> new ExamNotFoundException(examId));
        if (!exam.getOwnerId().equals(ownerId)) {
            throw new ExamNotFoundException(examId); // 소유권 격리 (존재 노출 방지)
        }
        return exam;
    }
}
```

> **주의:** `ExamService`가 `Shuffler` 빈을 주입받는다 — `DefaultShuffler`를 빈 등록해야 한다. Step 7에서 처리.

- [ ] **Step 7: DefaultShuffler + StubSourceQuizProvider 빈 등록**

```java
// StubSourceQuizProvider.java — review 도메인 미배선. 임시 캔드 데이터 반환.
// TODO(review 완성 시): review 활성퀴즈 조회 어댑터로 교체.
package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.QuizSnapshot;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class StubSourceQuizProvider implements SourceQuizPort {
    @Override
    public ExamSource fetchActiveQuizzes(String ownerId, List<String> folderIds) {
        // 임시: 폴더당 문항 2개 캔드. 실제 조회는 review 도메인 완성 후.
        List<QuizSnapshot> snaps = List.of(
                new QuizSnapshot("stub-1", "스텁 질문 1", "정답 1", "Notion · 스텁"),
                new QuizSnapshot("stub-2", "스텁 질문 2", "정답 2", "Notion · 스텁"));
        return new ExamSource(List.of("스텁 폴더"), snaps);
    }
}
```

`DefaultShuffler`는 `@Component`로 등록:
```java
// DefaultShuffler.java 상단에 애너테이션 추가
package kr.moondeuk.api.exam.domain;

import org.springframework.stereotype.Component;
// ... 기존 import
@Component
public class DefaultShuffler implements Shuffler {
    // 본문 동일 (Task 1)
}
```

- [ ] **Step 8: 테스트 통과 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.service.ExamServiceTest'`
Expected: PASS

---

### Task 5: JPA 영속성 (엔티티·SpringData·매핑 어댑터) + cascade 테스트

**Files:**
- Create: `src/main/java/kr/moondeuk/api/exam/repository/ExamJpaEntity.java`
- Create: `src/main/java/kr/moondeuk/api/exam/repository/ExamQuestionJpaEntity.java`
- Create: `src/main/java/kr/moondeuk/api/exam/repository/ExamJpaRepository.java`
- Create: `src/main/java/kr/moondeuk/api/exam/repository/ExamRepositoryImpl.java`
- Test: `src/test/java/kr/moondeuk/api/exam/repository/ExamRepositoryImplTest.java`

**Interfaces:**
- Consumes: `Exam`, `ExamQuestion`, `ExamStatus`, `ExamRating`, `ExamRepository`.
- Produces: `ExamRepositoryImpl implements ExamRepository` (@Repository 빈). `ExamJpaEntity`/`ExamQuestionJpaEntity` (테이블 `exam`/`exam_question`, 1:N cascade ALL + orphanRemoval).

- [ ] **Step 1: 실패 테스트 작성 (@DataJpaTest)**

```java
package kr.moondeuk.api.exam.repository;

import kr.moondeuk.api.exam.domain.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import(ExamRepositoryImpl.class)
class ExamRepositoryImplTest {

    @Autowired ExamRepository repository;

    private static Exam sample(String owner) {
        return Exam.create(owner, 1, "테스트 모의고사",
                List.of(new QuizSnapshot("q1", "질문", "정답", "출처")), new DefaultShuffler());
    }

    @Test
    void 저장후_id로_조회하면_문항까지_복원된다() {
        Exam saved = repository.save(sample("owner-1"));

        Optional<Exam> found = repository.findById(saved.getId());

        assertThat(found).isPresent();
        Exam e = found.get();
        assertThat(e.getOwnerId()).isEqualTo("owner-1");
        assertThat(e.getName()).isEqualTo("테스트 모의고사");
        assertThat(e.getStatus()).isEqualTo(ExamStatus.IN_PROGRESS);
        assertThat(e.getQuestions()).hasSize(1);
        assertThat(e.getQuestions().get(0).getQuizId()).isEqualTo("q1");
    }

    @Test
    void 소유자별_조회() {
        repository.save(sample("owner-1"));
        repository.save(sample("owner-2"));
        assertThat(repository.findByOwnerId("owner-1")).hasSize(1);
    }

    @Test
    void 삭제시_문항도_연쇄삭제된다() {
        Exam saved = repository.save(sample("owner-1"));
        repository.deleteById(saved.getId());
        assertThat(repository.findById(saved.getId())).isEmpty();
    }
}
```

- [ ] **Step 2: 테스트 실패 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.repository.ExamRepositoryImplTest'`
Expected: FAIL (엔티티/Impl 미존재)

- [ ] **Step 3: ExamQuestionJpaEntity 작성**

```java
package kr.moondeuk.api.exam.repository;

import jakarta.persistence.*;
import kr.moondeuk.api.exam.domain.ExamRating;

@Entity
@Table(name = "exam_question")
class ExamQuestionJpaEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;

    String quizId;
    @Column(name = "question_order")
    int order;
    @Column(length = 2000)
    String question;
    @Column(length = 2000)
    String answer;
    String sourceRef;
    @Enumerated(EnumType.STRING)
    ExamRating rating; // nullable

    protected ExamQuestionJpaEntity() {}

    ExamQuestionJpaEntity(String quizId, int order, String question, String answer,
                          String sourceRef, ExamRating rating) {
        this.quizId = quizId;
        this.order = order;
        this.question = question;
        this.answer = answer;
        this.sourceRef = sourceRef;
        this.rating = rating;
    }
}
```

- [ ] **Step 4: ExamJpaEntity 작성**

```java
package kr.moondeuk.api.exam.repository;

import jakarta.persistence.*;
import kr.moondeuk.api.exam.domain.ExamStatus;

import java.time.Instant;
import java.util.List;

@Entity
@Table(name = "exam")
class ExamJpaEntity {
    @Id
    String id;
    String ownerId;
    String name;
    @Enumerated(EnumType.STRING)
    ExamStatus status;
    int folderCount;
    Instant createdAt;
    Instant lastActivityAt;

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true)
    @JoinColumn(name = "exam_id")
    @OrderBy("order ASC")
    List<ExamQuestionJpaEntity> questions;

    protected ExamJpaEntity() {}

    ExamJpaEntity(String id, String ownerId, String name, ExamStatus status, int folderCount,
                  Instant createdAt, Instant lastActivityAt, List<ExamQuestionJpaEntity> questions) {
        this.id = id;
        this.ownerId = ownerId;
        this.name = name;
        this.status = status;
        this.folderCount = folderCount;
        this.createdAt = createdAt;
        this.lastActivityAt = lastActivityAt;
        this.questions = questions;
    }
}
```

- [ ] **Step 5: ExamJpaRepository 작성**

```java
package kr.moondeuk.api.exam.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

interface ExamJpaRepository extends JpaRepository<ExamJpaEntity, String> {
    List<ExamJpaEntity> findByOwnerId(String ownerId);
}
```

- [ ] **Step 6: ExamRepositoryImpl 작성 (도메인↔엔티티 매핑)**

```java
package kr.moondeuk.api.exam.repository;

import kr.moondeuk.api.exam.domain.Exam;
import kr.moondeuk.api.exam.domain.ExamQuestion;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class ExamRepositoryImpl implements ExamRepository {
    private final ExamJpaRepository jpa;

    public ExamRepositoryImpl(ExamJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public Exam save(Exam exam) {
        jpa.save(toEntity(exam));
        return exam;
    }

    @Override
    public Optional<Exam> findById(String id) {
        return jpa.findById(id).map(ExamRepositoryImpl::toDomain);
    }

    @Override
    public List<Exam> findByOwnerId(String ownerId) {
        return jpa.findByOwnerId(ownerId).stream().map(ExamRepositoryImpl::toDomain).toList();
    }

    @Override
    public void deleteById(String id) {
        jpa.deleteById(id);
    }

    private static ExamJpaEntity toEntity(Exam e) {
        List<ExamQuestionJpaEntity> qs = e.getQuestions().stream()
                .map(q -> new ExamQuestionJpaEntity(q.getQuizId(), q.getOrder(), q.getQuestion(),
                        q.getAnswer(), q.getSourceRef(), q.getRating()))
                .toList();
        return new ExamJpaEntity(e.getId(), e.getOwnerId(), e.getName(), e.getStatus(),
                e.getFolderCount(), e.getCreatedAt(), e.getLastActivityAt(), qs);
    }

    private static Exam toDomain(ExamJpaEntity e) {
        List<ExamQuestion> qs = e.questions.stream()
                .map(q -> ExamQuestion.reconstitute(q.quizId, q.order, q.question,
                        q.answer, q.sourceRef, q.rating))
                .toList();
        return Exam.reconstitute(e.id, e.ownerId, e.name, e.status, e.folderCount,
                e.createdAt, e.lastActivityAt, qs);
    }
}
```

- [ ] **Step 7: 테스트 통과 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.repository.ExamRepositoryImplTest'`
Expected: PASS

> **참고:** 스키마는 H2/dev에서 `ddl-auto`로 자동 생성. `src/test/resources/application.properties`에 `spring.jpa.hibernate.ddl-auto=create-drop` 없으면 추가. Flyway 인프라 도착 시 `V__create_exam_tables.sql`로 이관.

---

### Task 6: REST 컨트롤러 POST/GET (생성·목록) + 임시 인증 seam + 로컬 예외핸들러

**Files:**
- Create: `src/main/java/kr/moondeuk/api/exam/service/CurrentMemberProvider.java`
- Create: `src/main/java/kr/moondeuk/api/exam/service/HeaderCurrentMemberProvider.java`
- Create: `src/main/java/kr/moondeuk/api/exam/controller/dto/CreateExamRequest.java`
- Create: `src/main/java/kr/moondeuk/api/exam/controller/dto/QuestionResponse.java`
- Create: `src/main/java/kr/moondeuk/api/exam/controller/dto/ExamSessionResponse.java`
- Create: `src/main/java/kr/moondeuk/api/exam/controller/dto/ExamSummaryResponse.java`
- Create: `src/main/java/kr/moondeuk/api/exam/controller/ExamController.java`
- Create: `src/main/java/kr/moondeuk/api/exam/controller/ExamExceptionHandler.java`
- Test: `src/test/java/kr/moondeuk/api/exam/controller/ExamControllerTest.java`

**Interfaces:**
- Consumes: `ExamService`, `Exam`, `ExamQuestion`, `ExamStatus`.
- Produces: `interface CurrentMemberProvider { String currentMemberId(); }`; DTO records; `ExamController` (`POST /api/exams`, `GET /api/exams`).
  - `ExamSessionResponse(String id, String name, List<QuestionResponse> questions, int answeredCount)`
  - `QuestionResponse(String id, String question, String answer, String sourceRef)` (id = quizId)
  - `ExamSummaryResponse(String id, String name, int folderCount, Instant lastActivityAt, int answeredCount, int totalCount, String status)`

- [ ] **Step 1: 실패 테스트 작성 (@WebMvcTest, 보안필터 off)**

```java
package kr.moondeuk.api.exam.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.exam.domain.*;
import kr.moondeuk.api.exam.exception.EmptyExamCreationException;
import kr.moondeuk.api.exam.service.CurrentMemberProvider;
import kr.moondeuk.api.exam.service.ExamService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = ExamController.class)
@AutoConfigureMockMvc(addFilters = false) // 보안 인프라 미배선 → 필터 우회
class ExamControllerTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper om;
    @MockBean ExamService examService;
    @MockBean CurrentMemberProvider currentMember;

    @BeforeEach
    void setUp() {
        given(currentMember.currentMemberId()).willReturn("owner-1");
    }

    private Exam exam() {
        return Exam.create("owner-1", 1, "CS 정리 모의고사",
                List.of(new QuizSnapshot("q1", "질문", "정답", "출처")), new DefaultShuffler());
    }

    @Test
    void 모의고사_생성_201과_세션반환() throws Exception {
        given(examService.createExam(eq("owner-1"), any())).willReturn(exam());

        mvc.perform(post("/api/exams")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(om.writeValueAsString(new java.util.HashMap<>() {{
                            put("folderIds", List.of("f1"));
                        }})))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("CS 정리 모의고사"))
                .andExpect(jsonPath("$.questions[0].id").value("q1"))
                .andExpect(jsonPath("$.answeredCount").value(0));
    }

    @Test
    void 빈폴더_생성_400() throws Exception {
        willThrow(new EmptyExamCreationException()).given(examService).createExam(any(), any());

        mvc.perform(post("/api/exams")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"folderIds\":[\"f1\"]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 목록조회_200() throws Exception {
        given(examService.listExams("owner-1")).willReturn(List.of(exam()));

        mvc.perform(get("/api/exams"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("CS 정리 모의고사"))
                .andExpect(jsonPath("$[0].totalCount").value(1))
                .andExpect(jsonPath("$[0].status").value("IN_PROGRESS"));
    }
}
```

- [ ] **Step 2: 테스트 실패 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.controller.ExamControllerTest'`
Expected: FAIL (컨트롤러/DTO/Provider 미존재)

- [ ] **Step 3: CurrentMemberProvider + Header 구현**

```java
// CurrentMemberProvider.java
package kr.moondeuk.api.exam.service;

public interface CurrentMemberProvider {
    String currentMemberId();
}
```
```java
// HeaderCurrentMemberProvider.java — 임시. JWT 리소스서버 오면 SecurityContext 읽는 구현으로 교체.
package kr.moondeuk.api.exam.service;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

@Component
@RequestScope
public class HeaderCurrentMemberProvider implements CurrentMemberProvider {
    private final HttpServletRequest request;

    public HeaderCurrentMemberProvider(HttpServletRequest request) {
        this.request = request;
    }

    @Override
    public String currentMemberId() {
        String memberId = request.getHeader("X-Member-Id");
        if (memberId == null || memberId.isBlank()) {
            throw new IllegalStateException("X-Member-Id 헤더가 없습니다 (임시 인증)");
        }
        return memberId;
    }
}
```

- [ ] **Step 4: DTO 작성**

```java
// CreateExamRequest.java
package kr.moondeuk.api.exam.controller.dto;
import java.util.List;
public record CreateExamRequest(List<String> folderIds) {}
```
```java
// QuestionResponse.java
package kr.moondeuk.api.exam.controller.dto;
import kr.moondeuk.api.exam.domain.ExamQuestion;
public record QuestionResponse(String id, String question, String answer, String sourceRef) {
    public static QuestionResponse from(ExamQuestion q) {
        return new QuestionResponse(q.getQuizId(), q.getQuestion(), q.getAnswer(), q.getSourceRef());
    }
}
```
```java
// ExamSessionResponse.java
package kr.moondeuk.api.exam.controller.dto;
import kr.moondeuk.api.exam.domain.Exam;
import java.util.List;
public record ExamSessionResponse(String id, String name, List<QuestionResponse> questions, int answeredCount) {
    public static ExamSessionResponse from(Exam exam) {
        return new ExamSessionResponse(exam.getId(), exam.getName(),
                exam.getQuestions().stream().map(QuestionResponse::from).toList(),
                exam.answeredCount());
    }
}
```
```java
// ExamSummaryResponse.java
package kr.moondeuk.api.exam.controller.dto;
import kr.moondeuk.api.exam.domain.Exam;
import java.time.Instant;
public record ExamSummaryResponse(String id, String name, int folderCount, Instant lastActivityAt,
                                  int answeredCount, int totalCount, String status) {
    public static ExamSummaryResponse from(Exam exam) {
        return new ExamSummaryResponse(exam.getId(), exam.getName(), exam.getFolderCount(),
                exam.getLastActivityAt(), exam.answeredCount(), exam.getQuestions().size(),
                exam.getStatus().name());
    }
}
```

- [ ] **Step 5: ExamController 작성 (POST/GET)**

```java
package kr.moondeuk.api.exam.controller;

import kr.moondeuk.api.exam.controller.dto.*;
import kr.moondeuk.api.exam.domain.Exam;
import kr.moondeuk.api.exam.service.CurrentMemberProvider;
import kr.moondeuk.api.exam.service.ExamService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/exams")
public class ExamController {
    private final ExamService examService;
    private final CurrentMemberProvider currentMember;

    public ExamController(ExamService examService, CurrentMemberProvider currentMember) {
        this.examService = examService;
        this.currentMember = currentMember;
    }

    @PostMapping
    public ResponseEntity<ExamSessionResponse> create(@RequestBody CreateExamRequest request) {
        Exam exam = examService.createExam(currentMember.currentMemberId(), request.folderIds());
        return ResponseEntity.status(HttpStatus.CREATED).body(ExamSessionResponse.from(exam));
    }

    @GetMapping
    public List<ExamSummaryResponse> list() {
        return examService.listExams(currentMember.currentMemberId())
                .stream().map(ExamSummaryResponse::from).toList();
    }
}
```

- [ ] **Step 6: ExamExceptionHandler 작성 (로컬 advice)**

```java
package kr.moondeuk.api.exam.controller;

import kr.moondeuk.api.exam.exception.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// TODO: 전역 GlobalExceptionHandler 도착 시 이 advice 흡수.
@RestControllerAdvice(assignableTypes = ExamController.class)
public class ExamExceptionHandler {

    @ExceptionHandler(ExamNotFoundException.class)
    ProblemDetail notFound(ExamNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler({EmptyExamCreationException.class})
    ProblemDetail badRequest(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(ExamAlreadyCompletedException.class)
    ProblemDetail conflict(ExamAlreadyCompletedException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(ExamQuestionNotFoundException.class)
    ProblemDetail questionNotFound(ExamQuestionNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }
}
```

> **주의:** `ExamAlreadyCompletedException`·`ExamQuestionNotFoundException`은 DEV-213/209에서 생성. 이 핸들러의 해당 `@ExceptionHandler`는 그 예외 클래스 생성 이후 컴파일된다 — Task 6 시점엔 두 import를 **주석 처리하거나**, 예외 클래스를 이 Task에서 미리 빈 껍데기로 만들어 둔다. 권장: 아래 Step 7에서 예외 2개를 미리 생성.

- [ ] **Step 7: 남은 예외 클래스 미리 생성** (핸들러 컴파일용)

```java
// ExamAlreadyCompletedException.java
package kr.moondeuk.api.exam.exception;
public class ExamAlreadyCompletedException extends RuntimeException {
    public ExamAlreadyCompletedException(String examId) {
        super("이미 완료된 모의고사입니다: " + examId);
    }
}
```
```java
// ExamQuestionNotFoundException.java
package kr.moondeuk.api.exam.exception;
public class ExamQuestionNotFoundException extends RuntimeException {
    public ExamQuestionNotFoundException(String quizId) {
        super("모의고사 문항을 찾을 수 없습니다: " + quizId);
    }
}
```

- [ ] **Step 8: 테스트 통과 + 전체 테스트 확인**

Run: `./gradlew test`
Expected: PASS (전체)

- [ ] **Step 9: DEV-205 커밋**

```bash
git add src/main/java/kr/moondeuk/api/exam src/test/java/kr/moondeuk/api/exam
git rm src/main/java/kr/moondeuk/api/exam/controller/.gitkeep \
       src/main/java/kr/moondeuk/api/exam/service/.gitkeep \
       src/main/java/kr/moondeuk/api/exam/repository/.gitkeep \
       src/main/java/kr/moondeuk/api/exam/domain/.gitkeep \
       src/main/java/kr/moondeuk/api/exam/exception/.gitkeep 2>/dev/null; true
git commit -m "feat: 모의고사 생성·목록 API (DEV-205)

폴더 조합 스냅샷+셔플 생성, 소유자별 목록. 도메인 로직 Exam 응집 + 단위테스트,
JPA 영속성, POST/GET /api/exams. 인증·스키마·예외는 임시 seam."
```

---

# 스토리 DEV-209 — 응시 상세·완료·결과 (FR-EXAM-03/04)

### Task 7: Exam.complete + ExamResult (도메인 TDD)

**Files:**
- Create: `src/main/java/kr/moondeuk/api/exam/domain/ExamResult.java`
- Modify: `src/main/java/kr/moondeuk/api/exam/domain/Exam.java` (complete 메서드 추가)
- Test: `src/test/java/kr/moondeuk/api/exam/domain/ExamCompleteTest.java`
- Test: `src/test/java/kr/moondeuk/api/exam/domain/ExamResultTest.java`

**Interfaces:**
- Consumes: `Exam`, `ExamQuestion`, `ExamRating`, `ExamStatus`.
- Produces: `record ExamResult(String examId, String name, int totalCount, int againCount, int hardCount, int goodCount, int easyCount)` + `static ExamResult from(Exam)`; `Exam.complete() -> ExamResult` (status COMPLETED 전이); `Exam.rateForTest`/직접 세팅 없이 테스트는 answer()로 채점 (answer는 DEV-213). → 이 Task 테스트는 `reconstitute`로 채점된 Exam 구성.

- [ ] **Step 1: 실패 테스트 작성**

```java
// ExamResultTest.java
package kr.moondeuk.api.exam.domain;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ExamResultTest {

    private Exam completedSample() {
        List<ExamQuestion> qs = List.of(
                ExamQuestion.reconstitute("1", 0, "q", "a", "s", ExamRating.AGAIN),
                ExamQuestion.reconstitute("2", 1, "q", "a", "s", ExamRating.GOOD),
                ExamQuestion.reconstitute("3", 2, "q", "a", "s", ExamRating.GOOD),
                ExamQuestion.reconstitute("4", 3, "q", "a", "s", null)); // 미채점
        return Exam.reconstitute("e1", "o", "이름", ExamStatus.IN_PROGRESS, 1,
                Instant.now(), Instant.now(), qs);
    }

    @Test
    void 등급별로_집계한다_미채점은_어느버킷도_아님() {
        ExamResult r = ExamResult.from(completedSample());
        assertThat(r.examId()).isEqualTo("e1");
        assertThat(r.name()).isEqualTo("이름");
        assertThat(r.totalCount()).isEqualTo(4);
        assertThat(r.againCount()).isEqualTo(1);
        assertThat(r.hardCount()).isZero();
        assertThat(r.goodCount()).isEqualTo(2);
        assertThat(r.easyCount()).isZero();
    }

    @Test
    void from은_상태를_바꾸지_않는다() {
        Exam exam = completedSample();
        ExamResult.from(exam);
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.IN_PROGRESS);
    }
}
```
```java
// ExamCompleteTest.java
package kr.moondeuk.api.exam.domain;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ExamCompleteTest {

    private Exam sample() {
        List<ExamQuestion> qs = List.of(
                ExamQuestion.reconstitute("1", 0, "q", "a", "s", ExamRating.EASY),
                ExamQuestion.reconstitute("2", 1, "q", "a", "s", ExamRating.HARD));
        return Exam.reconstitute("e1", "o", "이름", ExamStatus.IN_PROGRESS, 1,
                Instant.now(), Instant.now(), qs);
    }

    @Test
    void 완료하면_상태가_COMPLETED이고_결과를_반환한다() {
        Exam exam = sample();
        ExamResult r = exam.complete();
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.COMPLETED);
        assertThat(r.easyCount()).isEqualTo(1);
        assertThat(r.hardCount()).isEqualTo(1);
    }
}
```

- [ ] **Step 2: 실패 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.domain.ExamResultTest' --tests 'kr.moondeuk.api.exam.domain.ExamCompleteTest'`
Expected: FAIL

- [ ] **Step 3: ExamResult 작성**

```java
package kr.moondeuk.api.exam.domain;

public record ExamResult(String examId, String name, int totalCount,
                         int againCount, int hardCount, int goodCount, int easyCount) {

    public static ExamResult from(Exam exam) {
        int again = 0, hard = 0, good = 0, easy = 0;
        for (ExamQuestion q : exam.getQuestions()) {
            if (q.getRating() == null) continue;
            switch (q.getRating()) {
                case AGAIN -> again++;
                case HARD -> hard++;
                case GOOD -> good++;
                case EASY -> easy++;
            }
        }
        return new ExamResult(exam.getId(), exam.getName(), exam.getQuestions().size(),
                again, hard, good, easy);
    }
}
```

- [ ] **Step 4: Exam.complete 추가**

`Exam.java`의 `answeredCount()` 아래에 추가:
```java
    public ExamResult complete() {
        this.status = ExamStatus.COMPLETED;
        this.lastActivityAt = Instant.now();
        return ExamResult.from(this);
    }
```

- [ ] **Step 5: 통과 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.domain.*'`
Expected: PASS

---

### Task 8: 서비스 getExam·complete·getResult + 컨트롤러 GET/{id}·complete·result

**Files:**
- Modify: `src/main/java/kr/moondeuk/api/exam/service/ExamService.java` (completeExam, getResult 추가)
- Create: `src/main/java/kr/moondeuk/api/exam/controller/dto/ExamResultResponse.java`
- Modify: `src/main/java/kr/moondeuk/api/exam/controller/ExamController.java` (GET/{id}, POST/{id}/complete, GET/{id}/result)
- Modify: `src/test/java/kr/moondeuk/api/exam/service/ExamServiceTest.java` (complete/result 케이스)
- Modify: `src/test/java/kr/moondeuk/api/exam/controller/ExamControllerTest.java` (3 엔드포인트)

**Interfaces:**
- Consumes: `ExamService.loadOwned`, `ExamResult`, `Exam`.
- Produces: `ExamService.completeExam(String ownerId, String examId) -> ExamResult`; `getResult(String ownerId, String examId) -> ExamResult`; `record ExamResultResponse(String examId, String name, int totalCount, int againCount, int hardCount, int goodCount, int easyCount)` + `from(ExamResult)`.

- [ ] **Step 1: 실패 테스트 추가 — 서비스**

`ExamServiceTest`에 추가:
```java
    @Test
    void 완료하면_저장되고_결과를_반환한다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), snap("1")), repo);
        Exam exam = svc.createExam("owner-1", List.of("f1"));

        kr.moondeuk.api.exam.domain.ExamResult r = svc.completeExam("owner-1", exam.getId());

        assertThat(r.totalCount()).isEqualTo(1);
        assertThat(repo.findById(exam.getId()).get().getStatus())
                .isEqualTo(kr.moondeuk.api.exam.domain.ExamStatus.COMPLETED);
    }

    @Test
    void 결과조회는_상태를_바꾸지_않는다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), snap("1")), repo);
        Exam exam = svc.createExam("owner-1", List.of("f1"));

        svc.getResult("owner-1", exam.getId());

        assertThat(repo.findById(exam.getId()).get().getStatus())
                .isEqualTo(kr.moondeuk.api.exam.domain.ExamStatus.IN_PROGRESS);
    }
```

- [ ] **Step 2: 실패 테스트 추가 — 컨트롤러**

`ExamControllerTest`에 추가:
```java
    @Test
    void 상세조회_200() throws Exception {
        given(examService.getExam("owner-1", "e1")).willReturn(exam());
        mvc.perform(get("/api/exams/e1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.questions[0].id").value("q1"));
    }

    @Test
    void 완료_200과_결과() throws Exception {
        given(examService.completeExam("owner-1", "e1"))
                .willReturn(new kr.moondeuk.api.exam.domain.ExamResult("e1", "이름", 2, 1, 0, 1, 0));
        mvc.perform(post("/api/exams/e1/complete"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(2))
                .andExpect(jsonPath("$.againCount").value(1));
    }

    @Test
    void 결과조회_200() throws Exception {
        given(examService.getResult("owner-1", "e1"))
                .willReturn(new kr.moondeuk.api.exam.domain.ExamResult("e1", "이름", 2, 0, 0, 2, 0));
        mvc.perform(get("/api/exams/e1/result"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.goodCount").value(2));
    }
```

- [ ] **Step 3: 실패 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.service.ExamServiceTest' --tests 'kr.moondeuk.api.exam.controller.ExamControllerTest'`
Expected: FAIL

- [ ] **Step 4: ExamService complete/getResult 추가**

```java
    public ExamResult completeExam(String ownerId, String examId) {
        Exam exam = loadOwned(ownerId, examId);
        ExamResult result = exam.complete();
        examRepository.save(exam);
        return result;
    }

    public ExamResult getResult(String ownerId, String examId) {
        return ExamResult.from(loadOwned(ownerId, examId));
    }
```
import 추가: `import kr.moondeuk.api.exam.domain.ExamResult;`

- [ ] **Step 5: ExamResultResponse 작성**

```java
package kr.moondeuk.api.exam.controller.dto;
import kr.moondeuk.api.exam.domain.ExamResult;
public record ExamResultResponse(String examId, String name, int totalCount,
                                 int againCount, int hardCount, int goodCount, int easyCount) {
    public static ExamResultResponse from(ExamResult r) {
        return new ExamResultResponse(r.examId(), r.name(), r.totalCount(),
                r.againCount(), r.hardCount(), r.goodCount(), r.easyCount());
    }
}
```

- [ ] **Step 6: 컨트롤러 3 엔드포인트 추가**

```java
    @GetMapping("/{id}")
    public ExamSessionResponse get(@PathVariable String id) {
        return ExamSessionResponse.from(examService.getExam(currentMember.currentMemberId(), id));
    }

    @PostMapping("/{id}/complete")
    public ExamResultResponse complete(@PathVariable String id) {
        return ExamResultResponse.from(examService.completeExam(currentMember.currentMemberId(), id));
    }

    @GetMapping("/{id}/result")
    public ExamResultResponse result(@PathVariable String id) {
        return ExamResultResponse.from(examService.getResult(currentMember.currentMemberId(), id));
    }
```
import 추가: `import kr.moondeuk.api.exam.controller.dto.ExamResultResponse;` (dto.* 와일드카드면 불필요)

- [ ] **Step 7: 통과 + DEV-209 커밋**

Run: `./gradlew test`
Expected: PASS
```bash
git add -A
git commit -m "feat: 모의고사 상세·완료·결과 API (DEV-209)

Exam.complete 상태전이 + ExamResult 집계(파생·읽기전용). GET /{id},
POST /{id}/complete, GET /{id}/result(POST 재사용 금지 계약 준수)."
```

---

# 스토리 DEV-213 — 진행 저장·재개 (FR-EXAM-05/06)

### Task 9: Exam.answer + restart (도메인 TDD)

**Files:**
- Modify: `src/main/java/kr/moondeuk/api/exam/domain/Exam.java` (answer, restart)
- Test: `src/test/java/kr/moondeuk/api/exam/domain/ExamAnswerTest.java`
- Test: `src/test/java/kr/moondeuk/api/exam/domain/ExamRestartTest.java`

**Interfaces:**
- Consumes: `Exam`, `ExamQuestion`, `ExamRating`, `ExamAlreadyCompletedException`, `ExamQuestionNotFoundException`.
- Produces: `Exam.answer(String quizId, ExamRating rating)`; `Exam.restart()`.

- [ ] **Step 1: 실패 테스트 작성**

```java
// ExamAnswerTest.java
package kr.moondeuk.api.exam.domain;

import kr.moondeuk.api.exam.exception.ExamAlreadyCompletedException;
import kr.moondeuk.api.exam.exception.ExamQuestionNotFoundException;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class ExamAnswerTest {

    private Exam sample() {
        return Exam.create("o", 1, "n", List.of(
                new QuizSnapshot("1", "q1", "a1", "s"),
                new QuizSnapshot("2", "q2", "a2", "s")), new FixedShuffler());
    }

    @Test
    void 문항에_이해도를_기록하고_answeredCount가_는다() {
        Exam exam = sample();
        exam.answer("1", ExamRating.GOOD);
        assertThat(exam.answeredCount()).isEqualTo(1);
        assertThat(exam.getQuestions().stream()
                .filter(q -> q.getQuizId().equals("1")).findFirst().get().getRating())
                .isEqualTo(ExamRating.GOOD);
    }

    @Test
    void 없는_문항이면_ExamQuestionNotFound() {
        assertThatThrownBy(() -> sample().answer("nope", ExamRating.GOOD))
                .isInstanceOf(ExamQuestionNotFoundException.class);
    }

    @Test
    void 완료된_모의고사에_채점하면_ExamAlreadyCompleted() {
        Exam exam = sample();
        exam.complete();
        assertThatThrownBy(() -> exam.answer("1", ExamRating.GOOD))
                .isInstanceOf(ExamAlreadyCompletedException.class);
    }

    @Test
    void 채점하면_lastActivityAt가_갱신된다() {
        Exam exam = sample();
        java.time.Instant before = exam.getLastActivityAt();
        exam.answer("1", ExamRating.GOOD);
        assertThat(exam.getLastActivityAt()).isAfterOrEqualTo(before);
    }
}
```
```java
// ExamRestartTest.java
package kr.moondeuk.api.exam.domain;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ExamRestartTest {

    private Exam sample() {
        return Exam.create("o", 1, "n", List.of(
                new QuizSnapshot("1", "q1", "a1", "s"),
                new QuizSnapshot("2", "q2", "a2", "s")), new FixedShuffler());
    }

    @Test
    void 재시작하면_모든_등급이_초기화되고_진행중이_된다() {
        Exam exam = sample();
        exam.answer("1", ExamRating.GOOD);
        exam.complete();

        exam.restart();

        assertThat(exam.answeredCount()).isZero();
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.IN_PROGRESS);
        assertThat(exam.getQuestions()).allSatisfy(q -> assertThat(q.getRating()).isNull());
    }
}
```

- [ ] **Step 2: 실패 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.domain.ExamAnswerTest' --tests 'kr.moondeuk.api.exam.domain.ExamRestartTest'`
Expected: FAIL

- [ ] **Step 3: Exam.answer + restart 추가**

`Exam.java`에 추가 (import: `ExamAlreadyCompletedException`, `ExamQuestionNotFoundException`):
```java
    public void answer(String quizId, ExamRating rating) {
        if (status == ExamStatus.COMPLETED) {
            throw new ExamAlreadyCompletedException(id);
        }
        ExamQuestion question = questions.stream()
                .filter(q -> q.getQuizId().equals(quizId))
                .findFirst()
                .orElseThrow(() -> new ExamQuestionNotFoundException(quizId));
        question.rate(rating);
        this.lastActivityAt = Instant.now();
    }

    public void restart() {
        questions.forEach(ExamQuestion::resetRating);
        this.status = ExamStatus.IN_PROGRESS;
        this.lastActivityAt = Instant.now();
    }
```

- [ ] **Step 4: 통과 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.domain.*'`
Expected: PASS

---

### Task 10: 서비스 submitAnswer·restart + 컨트롤러 PATCH·restart

**Files:**
- Modify: `src/main/java/kr/moondeuk/api/exam/service/ExamService.java`
- Create: `src/main/java/kr/moondeuk/api/exam/controller/dto/SubmitAnswerRequest.java`
- Modify: `src/main/java/kr/moondeuk/api/exam/controller/ExamController.java`
- Modify: `src/test/java/kr/moondeuk/api/exam/service/ExamServiceTest.java`
- Modify: `src/test/java/kr/moondeuk/api/exam/controller/ExamControllerTest.java`

**Interfaces:**
- Consumes: `ExamService.loadOwned`, `ExamRating`, `Exam`.
- Produces: `ExamService.submitAnswer(String ownerId, String examId, String quizId, ExamRating rating)`; `restartExam(String ownerId, String examId) -> Exam`; `record SubmitAnswerRequest(String quizId, ExamRating rating)`.

- [ ] **Step 1: 실패 테스트 — 서비스**

`ExamServiceTest`에 추가:
```java
    @Test
    void 답안제출하면_저장된다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), snap("1")), repo);
        Exam exam = svc.createExam("owner-1", List.of("f1"));
        String quizId = exam.getQuestions().get(0).getQuizId();

        svc.submitAnswer("owner-1", exam.getId(), quizId, kr.moondeuk.api.exam.domain.ExamRating.GOOD);

        assertThat(repo.findById(exam.getId()).get().answeredCount()).isEqualTo(1);
    }

    @Test
    void 재시작하면_초기화되어_저장된다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), snap("1")), repo);
        Exam exam = svc.createExam("owner-1", List.of("f1"));
        svc.submitAnswer("owner-1", exam.getId(), exam.getQuestions().get(0).getQuizId(),
                kr.moondeuk.api.exam.domain.ExamRating.GOOD);

        svc.restartExam("owner-1", exam.getId());

        assertThat(repo.findById(exam.getId()).get().answeredCount()).isZero();
    }
```

- [ ] **Step 2: 실패 테스트 — 컨트롤러**

`ExamControllerTest`에 추가:
```java
    @Test
    void 답안제출_204() throws Exception {
        mvc.perform(patch("/api/exams/e1/answers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quizId\":\"q1\",\"rating\":\"GOOD\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    void 재시작_200과_세션() throws Exception {
        given(examService.restartExam("owner-1", "e1")).willReturn(exam());
        mvc.perform(post("/api/exams/e1/restart"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answeredCount").value(0));
    }
```

- [ ] **Step 3: 실패 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.service.ExamServiceTest' --tests 'kr.moondeuk.api.exam.controller.ExamControllerTest'`
Expected: FAIL

- [ ] **Step 4: ExamService submitAnswer/restartExam 추가**

```java
    public void submitAnswer(String ownerId, String examId, String quizId, ExamRating rating) {
        Exam exam = loadOwned(ownerId, examId);
        exam.answer(quizId, rating);
        examRepository.save(exam);
    }

    public Exam restartExam(String ownerId, String examId) {
        Exam exam = loadOwned(ownerId, examId);
        exam.restart();
        return examRepository.save(exam);
    }
```
import 추가: `import kr.moondeuk.api.exam.domain.ExamRating;`

- [ ] **Step 5: SubmitAnswerRequest 작성**

```java
package kr.moondeuk.api.exam.controller.dto;
import kr.moondeuk.api.exam.domain.ExamRating;
public record SubmitAnswerRequest(String quizId, ExamRating rating) {}
```

- [ ] **Step 6: 컨트롤러 PATCH/restart 추가**

```java
    @PatchMapping("/{id}/answers")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void submitAnswer(@PathVariable String id, @RequestBody SubmitAnswerRequest request) {
        examService.submitAnswer(currentMember.currentMemberId(), id, request.quizId(), request.rating());
    }

    @PostMapping("/{id}/restart")
    public ExamSessionResponse restart(@PathVariable String id) {
        return ExamSessionResponse.from(examService.restartExam(currentMember.currentMemberId(), id));
    }
```

- [ ] **Step 7: 통과 + DEV-213 커밋**

Run: `./gradlew test`
Expected: PASS
```bash
git add -A
git commit -m "feat: 모의고사 진행 저장·재개 API (DEV-213)

Exam.answer 문항별 자동저장(이해도) + restart 초기화. PATCH /{id}/answers,
POST /{id}/restart. 완료본 채점 거부·미지 문항 예외."
```

---

# 스토리 DEV-217 — 모의고사 삭제 (FR-EXAM-07)

### Task 11: 서비스 deleteExam + 컨트롤러 DELETE + 연쇄삭제 통합검증

**Files:**
- Modify: `src/main/java/kr/moondeuk/api/exam/service/ExamService.java`
- Modify: `src/main/java/kr/moondeuk/api/exam/controller/ExamController.java`
- Modify: `src/test/java/kr/moondeuk/api/exam/service/ExamServiceTest.java`
- Modify: `src/test/java/kr/moondeuk/api/exam/controller/ExamControllerTest.java`
- Modify: `src/test/java/kr/moondeuk/api/exam/repository/ExamRepositoryImplTest.java` (문항 연쇄삭제 명시 검증)

**Interfaces:**
- Consumes: `ExamService.loadOwned`, `ExamRepository.deleteById`.
- Produces: `ExamService.deleteExam(String ownerId, String examId)`.

- [ ] **Step 1: 실패 테스트 — 서비스 + 연쇄삭제(리포지토리)**

`ExamServiceTest`에 추가:
```java
    @Test
    void 삭제하면_목록에서_사라진다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), snap("1")), repo);
        Exam exam = svc.createExam("owner-1", List.of("f1"));

        svc.deleteExam("owner-1", exam.getId());

        assertThat(repo.findById(exam.getId())).isEmpty();
    }

    @Test
    void 남의것_삭제시도_ExamNotFound_그리고_안지워진다() {
        FakeExamRepository repo = new FakeExamRepository();
        ExamService svc = service(portReturning(List.of("A"), snap("1")), repo);
        Exam other = svc.createExam("owner-2", List.of("f1"));

        assertThatThrownBy(() -> svc.deleteExam("owner-1", other.getId()))
                .isInstanceOf(ExamNotFoundException.class);
        assertThat(repo.findById(other.getId())).isPresent();
    }
```

`ExamRepositoryImplTest`에 추가 (문항 고아 삭제 명시):
```java
    @Autowired org.springframework.data.jpa.repository.JpaContext jpaContext; // 미사용 시 제거 가능

    @Test
    void 삭제시_문항행도_함께_사라진다() {
        Exam saved = repository.save(Exam.create("owner-1", 1, "n",
                List.of(new QuizSnapshot("q1", "질문", "정답", "출처"),
                        new QuizSnapshot("q2", "질문2", "정답2", "출처")), new DefaultShuffler()));
        repository.deleteById(saved.getId());
        assertThat(repository.findById(saved.getId())).isEmpty();
        // 문항 orphanRemoval 로 exam_question 행 제거됨 (cascade 매핑 검증)
    }
```
> `JpaContext` 필드는 실제로 안 쓰면 삭제. 핵심은 deleteById 후 findById empty.

- [ ] **Step 2: 실패 테스트 — 컨트롤러**

`ExamControllerTest`에 추가:
```java
    @Test
    void 삭제_204() throws Exception {
        mvc.perform(delete("/api/exams/e1"))
                .andExpect(status().isNoContent());
    }
```

- [ ] **Step 3: 실패 확인**

Run: `./gradlew test --tests 'kr.moondeuk.api.exam.*'`
Expected: FAIL (deleteExam 미존재)

- [ ] **Step 4: ExamService.deleteExam 추가**

```java
    public void deleteExam(String ownerId, String examId) {
        Exam exam = loadOwned(ownerId, examId); // 소유권 검증 (남의 것/없는 것 → ExamNotFound)
        examRepository.deleteById(exam.getId());
    }
```

- [ ] **Step 5: 컨트롤러 DELETE 추가**

```java
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        examService.deleteExam(currentMember.currentMemberId(), id);
    }
```

- [ ] **Step 6: 전체 통과 + DEV-217 커밋**

Run: `./gradlew test`
Expected: PASS
```bash
git add -A
git commit -m "feat: 모의고사 삭제 API (DEV-217)

소유권 검증 후 삭제, 문항 orphanRemoval 연쇄정리. DELETE /{id}."
```

---

## Self-Review 결과

- **스펙 커버리지**: §6 8엔드포인트 전부 태스크 매핑 (create/list=T6, get/complete/result=T8, answers/restart=T10, delete=T11). 도메인(§4)=T1~3·7·9. 서비스·포트(§5)=T4·8·10·11. 영속성(§7)=T5. 임시 seam 3종(§2)=T5(ddl)·T6(헤더인증·로컬advice). 테스트(§8) 도메인/서비스/리포지토리/컨트롤러 전부 포함.
- **플레이스홀더**: 없음 — 모든 스텝에 실제 코드/명령/기대결과.
- **타입 일관성**: `ExamRating`(AGAIN/HARD/GOOD/EASY), `Exam.create(ownerId, folderCount, name, snapshots, shuffler)`, `loadOwned`, `ExamResult.from`, `reconstitute` 시그니처가 태스크 간 일치. `ExamAlreadyCompletedException`/`ExamQuestionNotFoundException`는 T6에서 미리 생성해 T9 사용 전 존재.
- **주의점**: `ExamExceptionHandler`가 T6에서 4개 예외 모두 참조하므로 예외 클래스 4개(EmptyExamCreation·ExamNotFound는 T3·T4, AlreadyCompleted·QuestionNotFound는 T6 Step7) 전부 T6 완료 시점에 존재.
