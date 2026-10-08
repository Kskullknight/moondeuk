// A-1 잠금화면 동기화 계단 (DEV-524)
//
// 앱 잠금화면은 화면이 켜질 때마다 5분 스로틀로 큐를 동기화한다(AOS ReviewQueueSynchronizer.SYNC_TTL_MS):
// GET /api/reviews/today + GET /api/reviews/practice. 운영 하루 요청 대부분으로 추정되는 경로라 가장 먼저 민다.
// 둘 다 복습 카드↔퀴즈↔폴더↔보기 조인이고 상한이 없어 회원 카드 수에 비례해 무거워진다(시드: 40 / 120 / 325장).
//
// STEPS 는 초당 "요청" 수(기본 5,10,20,40,80) — 반복 1회가 요청 2건이라 반복은 그 절반으로 낸다.
// 실행: ./ops/loadtest.sh run a1-lockscreen.js [--direct] [-e STEPS=5,10] [-e HOLD=1m]
import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';
import { base, breakThresholds, jsonHeaders, ladder, LOGIN_USERS, loginMembers, steps } from './lib/common.js';

const RATES = steps('5,10,20,40,80');
const PEAK = RATES[RATES.length - 1];

export const options = {
  scenarios: {
    lockscreen: {
      executor: 'ramping-arrival-rate',
      startRate: RATES[0],
      timeUnit: '2s', // 2초에 R회 = 초당 R/2회 × 요청 2건 = 초당 R건
      preAllocatedVUs: Math.max(20, PEAK),
      maxVUs: Math.max(100, PEAK * 4),
      stages: ladder(RATES),
    },
  },
  setupTimeout: '5m',
  thresholds: breakThresholds('lockscreen'),
};

export async function setup() {
  return loginMembers(LOGIN_USERS);
}

export default function (members) {
  const m = members[exec.scenario.iterationInTest % members.length];
  const headers = jsonHeaders(m.access);
  const today = http.get(`${base()}/api/reviews/today`, { headers, tags: { api: 'reviews_today' } });
  check(today, { 'today 200': (r) => r.status === 200 });
  const practice = http.get(`${base()}/api/reviews/practice`, { headers, tags: { api: 'reviews_practice' } });
  check(practice, { 'practice 200': (r) => r.status === 200 });
}
