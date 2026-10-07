-- =============================================================================
-- 부하테스트 시드 — 회원·폴더·퀴즈·보기·복습 카드·복습 기록 (DEV-524)
--
-- 실행: moondeuk-infra `./ops/loadtest.sh prepare --seed-users N` 이 이 파일 앞에 `SET @seed_users := N;` 을 붙여
--       admin 계정으로 DB `moondeuk` 에 흘린다(Flyway 적용 뒤, 환경당 1회). 기본 설계값은 N = 10000.
-- 분포 근거: 운영 DB 실측(2026-10-06) — 회원 60%는 빈 회원, 데이터가 있는 회원의 상위 10%가 폴더 2·퀴즈 35·카드 39,
--            상위 1%가 폴더 5·퀴즈 110·카드 120, 최대 폴더 9·카드 325.
--
-- 회원 번호 n (1 … N)
--   활동 회원  n ≤ N/10       k6 가 로그인해 요청을 보낸다. 구글 subject `loadtest-user-<6자리 n>`,
--                             이메일 `lt<n>@loadtest.example.com` (토큰 email 과 같아야 로그인 때 UPDATE 가 안 난다)
--                             n mod 20 이 0~13 → 카드 40 (전부 오늘 대상), 14~18 → 120 (60장 대상), 19 → 325 (100장 대상)
--   배경 회원  다음 N*3/10    n mod 10 이 0~5 → 17, 6~8 → 35, 9 → 110 (일부만 오늘 대상)
--   빈 회원    나머지 60%
--
-- 앱 조회 조건에 맞춘 것 (develop c629ea9 코드 기준)
--   - provider = 'GOOGLE', external_subject = 토큰 sub 그대로 (AuthService·GoogleIdTokenVerifier)
--   - terms_agreed = 1 이 아니면 모든 API 가 403 (MemberAccessFilter). 약관 버전은 app.terms.current-version
--   - today·practice·cards 는 quiz_choices 에 choice_order = answer_number(0부터) 인 행이 있어야 카드를 돌려준다
--   - today 는 "모레 0시(KST) 이전" 이 마감인 카드를 전부(상한 없음) 돌려준다 → 오늘 대상이 아닌 카드는 2일 이상 뒤로
--   - 채점은 due_at > now 면 409 → 오늘 대상 카드는 과거 시각. 한 장은 한 번만 채점된다
--   - 새 카드 = state 'LEARNING' + stability·difficulty·max_stability·last_reviewed_at NULL, 복습한 카드 = 'REVIEW'
--
-- ID 는 UUID 형식을 지키는 결정적 값이다(엔티티별 첫 그룹 고정) — k6·검증 쿼리가 번호로 찾는다.
--   회원 a0000000-…-<n>, 폴더 b0000000-…-<n*16+j>, 퀴즈·카드 c0000000-…-<n*1024+i>, 복습 기록 d0000000-…-<같은 값>
-- =============================================================================

-- 안전장치: 회원이 한 명이라도 있는 DB(dev·prod 등)에 잘못 흘리면 여기서 에러로 멈춘다.
-- 부하테스트 환경은 시드 시점(prepare 5단계)에 회원이 0명이다. 조회만 하고 아무것도 쓰지 않는다 —
-- 회원이 있으면 서브쿼리가 2행을 돌려 "Subquery returns more than 1 row"(1242)가 나고, mysql 클라이언트는 첫 에러에서 멈춘다.
SET @loadtest_guard := (SELECT 1 FROM member UNION ALL SELECT 1 FROM member LIMIT 2);

SET @seed_users := COALESCE(@seed_users, 10000);
SET @active_users := FLOOR(@seed_users / 10);
SET @bg_users := FLOOR(@seed_users * 3 / 10);
SET @terms_version := '2026-08-28';
SET @now := UTC_TIMESTAMP();

-- 번호 테이블 1 … GREATEST(N, 400). 퀴즈 번호(최대 325)·폴더 번호(최대 9)도 여기서 꺼낸다
DROP TABLE IF EXISTS loadtest_seq;
CREATE TABLE loadtest_seq (n INT NOT NULL PRIMARY KEY);
INSERT INTO loadtest_seq (n)
SELECT t.n FROM (
  SELECT 1 + a.d + 10 * b.d + 100 * c.d + 1000 * e.d + 10000 * f.d + 100000 * g.d AS n
  FROM (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
        UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) a
  CROSS JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
        UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) b
  CROSS JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
        UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) c
  CROSS JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
        UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) e
  CROSS JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
        UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) f
  CROSS JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
        UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) g
) t
WHERE t.n <= GREATEST(@seed_users, 400);

-- 회원별 등급표: 폴더 수·퀴즈 수·오늘 대상 수
DROP TABLE IF EXISTS loadtest_member;
CREATE TABLE loadtest_member (
  n INT NOT NULL PRIMARY KEY,
  member_id VARCHAR(36) NOT NULL,
  active TINYINT(1) NOT NULL,
  folders INT NOT NULL,
  quizzes INT NOT NULL,
  due_quizzes INT NOT NULL
);
INSERT INTO loadtest_member (n, member_id, active, folders, quizzes, due_quizzes)
SELECT s.n,
       CONCAT('a0000000-0000-4000-8000-', LOWER(LPAD(HEX(s.n), 12, '0'))),
       s.n <= @active_users,
       CASE WHEN s.n <= @active_users THEN
              CASE WHEN s.n MOD 20 < 14 THEN 2 WHEN s.n MOD 20 < 19 THEN 5 ELSE 9 END
            WHEN s.n <= @active_users + @bg_users THEN
              CASE WHEN s.n MOD 10 < 6 THEN 1 WHEN s.n MOD 10 < 9 THEN 2 ELSE 5 END
            ELSE 0 END,
       CASE WHEN s.n <= @active_users THEN
              CASE WHEN s.n MOD 20 < 14 THEN 40 WHEN s.n MOD 20 < 19 THEN 120 ELSE 325 END
            WHEN s.n <= @active_users + @bg_users THEN
              CASE WHEN s.n MOD 10 < 6 THEN 17 WHEN s.n MOD 10 < 9 THEN 35 ELSE 110 END
            ELSE 0 END,
       CASE WHEN s.n <= @active_users THEN
              CASE WHEN s.n MOD 20 < 14 THEN 40 WHEN s.n MOD 20 < 19 THEN 60 ELSE 100 END
            WHEN s.n <= @active_users + @bg_users THEN
              CASE WHEN s.n MOD 10 < 6 THEN 3 WHEN s.n MOD 10 < 9 THEN 5 ELSE 10 END
            ELSE 0 END
FROM loadtest_seq s
WHERE s.n <= @seed_users;

-- 회원 — 전원 약관 동의·온보딩 완료, 가입일은 최근 30일에 고르게
INSERT INTO member (member_id, provider, external_subject, email, onboard_completed, created_at,
                    deleted_at, terms_agreed, terms_agreed_at, terms_version)
SELECT m.member_id, 'GOOGLE', CONCAT('loadtest-user-', LPAD(m.n, 6, '0')),
       CONCAT('lt', m.n, '@loadtest.example.com'), 1, @now - INTERVAL (m.n MOD 30) DAY,
       NULL, 1, @now - INTERVAL (m.n MOD 30) DAY, @terms_version
FROM loadtest_member m;

-- 크레딧 — 활동 회원은 생성 시나리오가 크레딧 부족으로 막히지 않게 넉넉히, 나머지는 가입 보너스와 같은 6
INSERT INTO member_credit (member_id, subscription_balance, balance, updated_at)
SELECT m.member_id, 0, IF(m.active, 1000, 6), @now
FROM loadtest_member m;

-- 폴더
INSERT INTO quiz_folder (folder_id, member_id, name, active, created_at, updated_at, is_deleted, is_example)
SELECT CONCAT('b0000000-0000-4000-8000-', LOWER(LPAD(HEX(m.n * 16 + s.n - 1), 12, '0'))),
       m.member_id, CONCAT('부하테스트 폴더 ', s.n), 1,
       @now - INTERVAL 20 DAY, @now - INTERVAL 20 DAY, 0, 0
FROM loadtest_member m
JOIN loadtest_seq s ON s.n <= m.folders;

-- 퀴즈 — i 번째 퀴즈는 폴더 (i mod 폴더 수) 에, 정답 위치는 i mod 4 (0부터)
INSERT INTO quiz (quiz_id, folder_id, question, active, created_at, updated_at, is_deleted,
                  answer_number, source_file_id, source_name, source_type)
SELECT CONCAT('c0000000-0000-4000-8000-', LOWER(LPAD(HEX(m.n * 1024 + s.n - 1), 12, '0'))),
       CONCAT('b0000000-0000-4000-8000-', LOWER(LPAD(HEX(m.n * 16 + (s.n - 1) MOD m.folders), 12, '0'))),
       CONCAT('부하테스트 문항 ', s.n, ' — 트랜잭션의 원자성과 지속성을 보장하기 위해 DBMS가 사용하는 기법으로 가장 알맞은 것은?'),
       1, @now - INTERVAL 20 DAY, @now - INTERVAL 20 DAY, 0,
       (s.n - 1) MOD 4, NULL, 'loadtest.pdf', 'FILE'
FROM loadtest_member m
JOIN loadtest_seq s ON s.n <= m.quizzes;

-- 보기 4개 (choice_order 0~3). answer_number 위치에 정답 문구
INSERT INTO quiz_choices (quiz_id, choice_order, choice)
SELECT q.quiz_id, o.d,
       IF(o.d = q.answer_number, '로그 기반 회복(WAL)과 체크포인트',
          ELT(o.d + 1, '인덱스 재구성', '정규화', '뷰 구체화', '버퍼 교체 정책'))
FROM quiz q
JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3) o
WHERE q.quiz_id LIKE 'c0000000-%';

-- 복습 카드
--   i < 오늘 대상 수: 과거 마감(최대 3일 연체). 짝수 i 는 새 카드(LEARNING), 홀수 i 는 복습한 카드(REVIEW)
--   나머지: 2~31일 뒤 마감인 REVIEW 카드 — today 의 "모레 0시 이전" 범위에 들어가지 않게
INSERT INTO review_card (quiz_id, stability, difficulty, state, due_at, last_reviewed_at, max_stability)
SELECT CONCAT('c0000000-0000-4000-8000-', LOWER(LPAD(HEX(m.n * 1024 + s.n - 1), 12, '0'))),
       CASE WHEN s.n - 1 < m.due_quizzes AND (s.n - 1) MOD 2 = 0 THEN NULL
            WHEN s.n - 1 < m.due_quizzes THEN 1 + (s.n MOD 9)
            ELSE 5 + (s.n MOD 40) END,
       CASE WHEN s.n - 1 < m.due_quizzes AND (s.n - 1) MOD 2 = 0 THEN NULL ELSE 3 + (s.n MOD 5) END,
       CASE WHEN s.n - 1 < m.due_quizzes AND (s.n - 1) MOD 2 = 0 THEN 'LEARNING' ELSE 'REVIEW' END,
       CASE WHEN s.n - 1 < m.due_quizzes THEN @now - INTERVAL (s.n MOD 72) HOUR - INTERVAL 1 MINUTE
            ELSE @now + INTERVAL (2 + s.n MOD 30) DAY END,
       CASE WHEN s.n - 1 < m.due_quizzes AND (s.n - 1) MOD 2 = 0 THEN NULL
            ELSE @now - INTERVAL (1 + s.n MOD 20) DAY END,
       CASE WHEN s.n - 1 < m.due_quizzes AND (s.n - 1) MOD 2 = 0 THEN NULL
            WHEN s.n - 1 < m.due_quizzes THEN 1 + (s.n MOD 9)
            ELSE 5 + (s.n MOD 40) END
FROM loadtest_member m
JOIN loadtest_seq s ON s.n <= m.quizzes;

-- 복습 기록 — REVIEW 카드마다 마지막 복습 1건(GOOD). summary 의 366일 기록 조회·today 의 gradedCount 무게를 운영과 비슷하게
INSERT INTO review_log (id, quiz_id, grade, overdue_days, reviewed_at)
SELECT CONCAT('d0000000', SUBSTRING(c.quiz_id, 9)), c.quiz_id, 'GOOD', 0, c.last_reviewed_at
FROM review_card c
WHERE c.quiz_id LIKE 'c0000000-%' AND c.state = 'REVIEW';

DROP TABLE loadtest_member;
DROP TABLE loadtest_seq;
