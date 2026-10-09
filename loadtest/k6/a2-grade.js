// A-2 채점 계단 (DEV-524)
//
// POST /api/reviews/cards/{quizId}/complete — 운영에서 자주 쓰는 유일한 쓰기 경로(하루 약 2,600건).
// FSRS 계산 → review_card 조건부 UPDATE(due_at 낙관적 잠금) → review_log INSERT → push_schedule 갱신(별도 트랜잭션).
//
// 같은 카드를 두 번 채점하면 409 라 반복마다 다른 카드를 쓴다: 전체 반복 번호 i 에 대해
// 회원 n = i mod 로그인 수 + 1 번째, 그 회원의 k = floor(i / 로그인 수) 번째 오늘 카드(시드에서 0 … dueCount-1 번 퀴즈).
// 1,000명 기준 카드 4.8만 장 — 기본 계단(5→80 rps, 칸 3분)은 약 3만 건이라 모자라지 않는다.
// 카드를 다 쓴 회원은 건너뛴다(요청 없이 넘어감, skipped 카운터).
//
// STEPS 는 초당 요청 수(기본 5,10,20,40,80).
// 실행: ./ops/loadtest.sh run a2-grade.js [--direct] [-e STEPS=...] — 환경당 한 번. 다시 돌리려면 환경을 새로 띄운다(시드 카드 소진)
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import exec from 'k6/execution';
import { base, breakThresholds, dueCount, jsonHeaders, ladder, LOGIN_USERS, loginMembers, quizId, steps } from './lib/common.js';

const RATES = steps('5,10,20,40,80');
const PEAK = RATES[RATES.length - 1];
const skipped = new Counter('grade_skipped_exhausted');
const CARD_OFFSET = parseInt(__ENV.CARD_OFFSET || '0', 10);
// 운영 채점 비율을 모르니 대부분 GOOD, 나머지를 섞는다 — FSRS 경로(AGAIN 은 안정도 리셋)를 고르게 탄다
const GRADES = ['GOOD', 'GOOD', 'GOOD', 'GOOD', 'GOOD', 'GOOD', 'EASY', 'HARD', 'AGAIN', 'GOOD'];

export const options = {
  scenarios: {
    grade: {
      executor: 'ramping-arrival-rate',
      startRate: RATES[0],
      timeUnit: '1s',
      preAllocatedVUs: Math.max(20, PEAK),
      maxVUs: Math.max(100, PEAK * 4),
      stages: ladder(RATES),
    },
  },
  setupTimeout: '5m',
  thresholds: breakThresholds('grade'),
};

export async function setup() {
  return loginMembers(LOGIN_USERS);
}

export default function (members) {
  const i = exec.scenario.iterationInTest;
  const m = members[i % members.length];
  // CARD_OFFSET: 같은 환경에서 두 번째 런이면 앞 런이 소진한 카드 번호를 건너뛴다(없으면 전부 409, 2026-10-08).
  // 앞 런 반복 수 ÷ 로그인 수 올림 이상으로 준다. 예: 3,560 반복·1,000명 → 4 이상
  const k = CARD_OFFSET + Math.floor(i / members.length);
  if (k >= dueCount(m.n)) {
    skipped.add(1);
    return;
  }
  const res = http.post(`${base()}/api/reviews/cards/${quizId(m.n, k)}/complete`,
    JSON.stringify({ grade: GRADES[i % GRADES.length] }),
    { headers: jsonHeaders(m.access), tags: { api: 'reviews_complete' } });
  check(res, { 'complete 204': (r) => r.status === 204 });
}
