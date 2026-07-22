# 모의고사(Exam) 백엔드 설계

Jira DEV-205 / 209 / 213 / 217 (FR-EXAM-01~07). 브랜치 `feature/exam-api` (← `develop`).
패키지 `kr.moondeuk.api.exam`. 상위 계약 문서: iOS `2026-07-15-mockexam-design.md`(= BE 계약),
`2026-07-16-backend-contract-requests.md` §3, ADR-0008(DI 포트 패턴).

## 1. 확정 정책 (스펙 + 사용자 결정)

> **정정 (2026-07-21):** 모의고사는 **객관식(MCQ) 풀이**다 — 이해도 4단계 자가평가가 아니다.
> 근거: `moondeuk-backend/docs/quiz-qa/quiz-quality-standard.md` §17–19 ("퀴즈는 객관식으로만 생성",
> "모의고사(FSRS 미적용): 선택지를 보고 푸는 일반 객관식"), `API_SPEC.md`(quiz.type=MCQ, choices, answer).
> 이전 판(이해도/`ExamRating` 모델)은 iOS `mockexam-design.md`를 잘못 따른 것 — 그 iOS 문서도 갱신 필요.

- **퀴즈 = 객관식(MCQ)**: `{question, choices[≥2], answer}` (answer는 choices 중 정답 1개). FSRS 복습/잠금화면은
  정답 보기만 보여주고 이해도 버튼을 쓰지만, **모의고사는 선택지를 보고 푸는 정오 채점**이다.
- **FSRS 무접촉** — 모의고사 결과는 exam에만 기록. review/FSRS 도메인 안 건드림.
- **채점 = 정오 판정** — 사용자가 선택한 보기(`selectedChoice`)가 `answer`와 같으면 정답. 이해도 없음.
- **문항 = 선택 폴더의 활성 퀴즈 전부 + 셔플.** 생성 시점 스냅샷(question·choices·answer 복사) —
  이후 원본 폴더·퀴즈 수정·삭제가 기존 모의고사에 영향 없음. 재개 시 문항 순서 동일. 보기 순서는 스냅샷 유지.
- **재응시** = `restart`로 진행 초기화(selectedChoice=null). 목록에 진행 중/완료 모두 유지.
- **자동 이름**: 폴더 1개 = "{폴더명} 모의고사", 복수 = "{첫 폴더명} 외 N개 모의고사". 사용자 입력 없음.
- **자동 저장**: 문항 선택마다 저장. 진행 중 세션 복수 허용.
- **빈 모의고사 금지**: 활성 퀴즈 0개 폴더 조합 생성 시 에러.
- **부정 방지**: 응시 세션 응답은 `{id, question, choices}`만 — `answer`는 숨김. 정답은 완료/결과에서만.
- `answeredCount` = selectedChoice 있는 문항 수 = 재개 위치(`questions[answeredCount]`).
- `lastActivityAt` = 마지막 선택 시각. 채점(정오 집계)은 complete/result 시.

## 1-1. 다이어그램 정합성 (2026-07-20 확인)

Figma 유스케이스 보드(UC-17/18/19/20/26)는 본 설계와 완전 일치.
Figma **시퀀스 보드는 구버전이었음**(coarse 5엔드포인트: `PUT /exams/id/save`로 위치+답안 통저장,
재개·결과를 `GET /exams/id` 공용, restart·complete·result 미표기)이라 iOS mockexam-design과 충돌했음.
**결정: iOS 계약(8엔드포인트) 유지 — 시퀀스 보드 이 계약에 맞춰 갱신 완료(2026-07-20).**
반영 내역(UC-18/19/26): ① 답안 저장 = PUT 통저장 → **PATCH /answers 문항별 자동저장** ② `POST /restart` 표기(재개 "처음부터" 분기)
③ `POST /complete` 표기 ④ 결과 = GET /exams/id 공용 → **`GET /exams/{id}/result` 읽기전용 별도**(§6 백엔드계약 준수).

## 2. 스코프

**포함**: 도메인 + 서비스 + JPA 영속성 + REST 컨트롤러.
**보류(팀원 공유 인프라 대기, 임시 seam으로 처리)**:

| 보류 인프라 | 임시 처리 | 교체 시점 |
|---|---|---|
| Security / JWT 리소스서버 | `CurrentMemberProvider` 인터페이스 + 임시 구현(헤더 `X-Member-Id`) | JWT 오면 SecurityContext 읽는 구현으로 |
| Flyway | `spring.jpa.hibernate.ddl-auto`(dev/H2 테스트) | Flyway 오면 `V__create_exam_tables.sql` 이관 |
| GlobalExceptionHandler(RFC9457) | exam 로컬 `@RestControllerAdvice` 최소 매핑 | 전역 핸들러 오면 흡수 |
| review 도메인(활성 퀴즈 조회) | `StubSourceQuizProvider`(빈/샘플 반환) | review 완성 시 실제 어댑터 |

## 3. 패키지 구조 (플랫 레이어드)

```
kr.moondeuk.api.exam
├─ domain/          # 순수 자바 (JPA·Spring 무의존) — 단위테스트 집중 대상
│  ├─ Exam.java              (애그리거트 루트, 도메인 로직 응집)
│  ├─ ExamQuestion.java      (스냅샷 문항 + choices/answer + selectedChoice)
│  ├─ ExamStatus.java        (enum: IN_PROGRESS, COMPLETED)
│  ├─ ExamResult.java        (집계 파생 record: 정오 카운트)
│  ├─ QuizSnapshot.java      (생성 입력 record: quizId, question, choices, answer, sourceRef)
│  ├─ ExamNaming.java        (자동 이름 생성 정적 헬퍼)
│  └─ Shuffler.java          (셔플 seam 인터페이스 — 테스트 결정성용)
├─ service/
│  ├─ ExamService.java       (@Service, 유스케이스 오케스트레이션)
│  ├─ SourceQuizPort.java    (folderIds→활성퀴즈 스냅샷 조회 인터페이스, exam 소유)
│  ├─ StubSourceQuizProvider.java  (임시 구현)
│  └─ CurrentMemberProvider.java + HeaderCurrentMemberProvider.java (임시)
├─ repository/
│  ├─ ExamRepository.java            (도메인 포트 인터페이스)
│  ├─ ExamJpaEntity.java + ExamQuestionJpaEntity.java  (@Entity, 1:N cascade)
│  ├─ ExamJpaRepository.java         (Spring Data JPA)
│  └─ ExamRepositoryImpl.java        (ExamRepository 구현, 도메인↔엔티티 매핑)
├─ controller/
│  ├─ ExamController.java
│  ├─ dto/ (CreateExamRequest, SubmitAnswerRequest, ExamSessionResponse,
│  │        ExamSummaryResponse, ExamResultResponse)
│  └─ ExamExceptionHandler.java      (로컬 @RestControllerAdvice)
└─ exception/
   ├─ ExamNotFoundException.java
   ├─ EmptyExamCreationException.java
   ├─ ExamAlreadyCompletedException.java
   └─ ExamQuestionNotFoundException.java
```

도메인 POJO는 순수 유지, JPA 엔티티는 repository에서 별도 매핑(기존 moondeuk-api 스타일 — 도메인/영속성 분리).

## 4. 도메인 모델

### Exam (애그리거트 루트)
| 필드 | 타입 | 비고 |
|---|---|---|
| id | String | UUID |
| ownerId | String | 소유자(memberId) |
| name | String | 자동 생성 |
| status | ExamStatus | IN_PROGRESS / COMPLETED |
| folderCount | int | 병합 폴더 수 |
| createdAt / lastActivityAt | Instant | |
| questions | List\<ExamQuestion> | 셔플 순서 고정 |

### ExamQuestion (스냅샷 문항 — 객관식)
| 필드 | 타입 | 비고 |
|---|---|---|
| quizId | String | 세션 내 식별 (submitAnswer 키) |
| order | int | 셔플 위치 (문항 순서) |
| question / sourceRef | String | 스냅샷 복사 |
| choices | List\<String> | 객관식 보기 (스냅샷 복사, 순서 유지) |
| answer | String | 정답 (choices 중 1개, 서버 보관 — 세션 응답엔 미노출) |
| selectedChoice | String (nullable) | 사용자가 고른 보기. null = 미응답 |
| `isCorrect()` | 파생 | selectedChoice != null && selectedChoice.equals(answer) |

### 도메인 로직 (엔티티에 응집 — 단위테스트 핵심)
- `Exam.create(ownerId, folderCount, name, List<QuizSnapshot> snapshots, Shuffler shuffler)`
  - snapshots 비면 `EmptyExamCreationException`
  - `shuffler`로 문항 순서 섞어 `ExamQuestion`(order 부여, choices/answer 복사) 생성 — **셔플 seam 주입**
  - status=IN_PROGRESS, 타임스탬프 now
- `answer(quizId, selectedChoice)` — 문항 조회(없으면 `ExamQuestionNotFoundException`), COMPLETED면 `ExamAlreadyCompletedException`, selectedChoice 기록 + lastActivityAt 갱신. (선택지가 choices에 없어도 저장은 허용 — 정오는 answer 비교로 판정)
- `restart()` — 전 문항 selectedChoice=null, status=IN_PROGRESS, lastActivityAt 갱신
- `complete()` — status=COMPLETED 전이 후 `ExamResult` 반환 (상태 전이 있음)
- `answeredCount()` — selectedChoice 비-null 문항 수
- `ExamResult.from(exam)` — 읽기전용 정오 집계(상태 불변, GET result용)

### ExamResult (파생 record)
`examId, name, totalCount, answeredCount, correctCount, incorrectCount`
- totalCount = questions.size(); answeredCount = selectedChoice 있는 수;
  correctCount = isCorrect() 수; incorrectCount = answered 중 오답 수 (미응답은 어느 쪽도 아님).

### 이름 생성
`ExamNaming.generate(List<String> folderNames)` (domain 정적 헬퍼, 단위테스트 대상)
- 1개: "{name} 모의고사" / 복수: "{firstName} 외 {N-1}개 모의고사"

## 5. 서비스 · 포트

```java
interface SourceQuizPort {
    ExamSource fetchActiveQuizzes(String ownerId, List<String> folderIds);
}
record ExamSource(List<String> folderNames, List<QuizSnapshot> snapshots) {}
```
`ExamService` 유스케이스: createExam / listExams / getExam / submitAnswer / restartExam /
completeExam / getResult / deleteExam. 각 메서드 소유권 검증(다른 owner → NotFound로 격리).
`createExam`: port 조회 → `ExamNaming` → `Exam.create` → repo 저장.
`getResult`: `ExamResult.from` 만 (읽기전용).

## 6. REST API (컨트롤러)

인증 필요(`/api/**`, 임시 `CurrentMemberProvider`). 에러는 로컬 advice.

| Story | Method Path | Req | Res | 도메인 |
|---|---|---|---|---|
| DEV-205 | `POST /api/exams` | `{folderIds:[]}` | ExamSessionResponse | createExam |
| DEV-205 | `GET /api/exams` | – | ExamSummaryResponse[] | listExams |
| DEV-209 | `GET /api/exams/{id}` | – | ExamSessionResponse | getExam (재개) |
| DEV-213 | `PATCH /api/exams/{id}/answers` | `{quizId, selectedChoice}` | 204 | submitAnswer |
| DEV-213 | `POST /api/exams/{id}/restart` | – | ExamSessionResponse | restartExam |
| DEV-209 | `POST /api/exams/{id}/complete` | – | ExamResultResponse | completeExam |
| DEV-209 | `GET /api/exams/{id}/result` | – | ExamResultResponse | getResult(읽기전용) |
| DEV-217 | `DELETE /api/exams/{id}` | – | 204 | deleteExam (cascade) |

응답 DTO (객관식): `ExamSessionResponse{id, name, questions[{id=quizId, question, choices[], sourceRef}], answeredCount}` — **answer·selectedChoice 미노출**(부정 방지); `ExamSummaryResponse{id, name, folderCount, lastActivityAt, answeredCount, totalCount, status}`; `ExamResultResponse{examId, name, totalCount, answeredCount, correctCount, incorrectCount}`.

> **iOS 계약 갱신 필요**: 기존 iOS `mockexam-design.md`의 `ExamQuestion{question,answer,sourceRef}`·`Rating`·이해도 분포 DTO는 폐기 — 위 객관식 DTO(choices/selectedChoice/정오)로 iOS 스펙·`BackendDTO.swift` 갱신해야 통합됨(별도 세션).

예외 매핑(로컬 advice): NotFound→404, EmptyExamCreation→400, AlreadyCompleted→409, QuestionNotFound→404.

## 7. 영속성

- `ExamJpaEntity` 1 ─< `ExamQuestionJpaEntity` N, `cascade=ALL, orphanRemoval=true` (DELETE 연쇄정리 = FR-EXAM-07).
- `ExamQuestionJpaEntity`: choices는 `@ElementCollection`(별도 테이블 `exam_question_choices`), answer·selectedChoice는 컬럼.
- 재저장 시 in-place 업데이트(selectedChoice만 변경, choices/answer/문항행 불변).
- 도메인 ↔ 엔티티 매핑은 `ExamRepositoryImpl`에서. 도메인은 JPA 무의존.
- 스키마: 당장 `ddl-auto`(H2 테스트/dev). Flyway 인프라 오면 마이그레이션 SQL 이관.

## 8. 테스트

**도메인 단위(순수 자바, 다수)** — 프로젝트 핵심 목표:
- `ExamCreateTest`: 스냅샷→문항 매핑, 셔플 결정성(시드 Shuffler), 빈 스냅샷 예외, status/folderCount/타임스탬프
- `ExamAnswerTest`: selectedChoice 기록, 미지 quizId 예외, COMPLETED 거부, lastActivityAt, answeredCount
- `ExamRestartTest`: selectedChoice 초기화, status 리셋
- `ExamCompleteTest`: status 전이, 미응답 처리
- `ExamResultTest`: 정오 집계(correct/incorrect/미응답), 읽기전용(상태 불변)
- `ExamNamingTest`: 단수/복수 규칙
- `ExamServiceTest`: 인메모리 fake repo + fake port — createExam 배선, 소유권 격리, delete

**통합(MockMvc + H2)**: 8개 엔드포인트, 소유권 격리(남의 exam 404), DELETE 연쇄.

## 9. 작업 순서 (통합 브랜치, 스토리별 커밋)

1. **DEV-205** — 도메인(Exam/ExamQuestion/…) + 도메인 테스트 + create/list 서비스·포트·스텁 + JPA + `POST/GET /api/exams`
2. **DEV-209** — get/complete/result 서비스 + `GET /{id}`, `POST /{id}/complete`, `GET /{id}/result`
3. **DEV-213** — submitAnswer/restart + `PATCH /{id}/answers`, `POST /{id}/restart`
4. **DEV-217** — deleteExam + `DELETE /{id}` cascade 검증
