// C 생성 중 API 간섭 (DEV-524)
//
// 운영 태스크는 1개라 PDF 생성이 몰리면 같은 태스크의 일반 API(잠금화면 동기화)가 느려질 수 있다.
// 잠금화면 동기화(today + practice)를 운영 피크 수준으로 고정해 두고, 생성 동시 수만 계단으로 올린다.
// 판정: 동기화 p95 > 1초 또는 실패율 > 1% 면 멈춘다(= 생성 N건 동시에서 일반 사용자가 체감하는 악화).
// 생성 쪽 지표(generation_seconds·generation_success)는 기록만 한다 — 터짐 판정은 B 에서.
//
// env:
//   BG_RPS    고정 동기화 부하, 초당 요청 수(기본 8 ≈ 운영 피크 1분 7.5 rps, 2026-10-06)
//   STEPS     동시 생성 수(기본 1,2,4,8), HOLD 기본 5m
//   WARMUP    생성 없이 동기화만 재는 기준선 구간, 초(기본 120)
// 실행: ./ops/loadtest.sh run c-interference.js [-e SAMPLES=...] [-e BG_RPS=8] [--timeout-min 90]
import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';
import { base, breakThresholds, jsonHeaders, ladder, LOGIN_USERS, loginMembers, steps } from './lib/common.js';
import { generateOnce } from './lib/generate.js';

const LEVELS = steps('1,2,4,8');
const BG_RPS = parseInt(__ENV.BG_RPS || '8', 10);
const WARMUP_S = parseInt(__ENV.WARMUP || '120', 10); // 생성 없는 기준선 구간(초)

// 계단 전체 길이(초) — 동기화 부하는 생성 계단보다 앞뒤로 조금씩 길게 깐다
const seconds = (d) => {
  const m = /^(\d+)(s|m|h)$/.exec(d);
  return m ? parseInt(m[1], 10) * { s: 1, m: 60, h: 3600 }[m[2]] : 0;
};
const LADDER = ladder(LEVELS, '5m');
const LADDER_S = LADDER.reduce((sum, st) => sum + seconds(st.duration), 0);

export const options = {
  scenarios: {
    lockscreen: {
      executor: 'constant-arrival-rate',
      rate: BG_RPS,
      timeUnit: '2s', // 반복 1회 = 요청 2건
      duration: `${WARMUP_S + LADDER_S + 60}s`,
      preAllocatedVUs: Math.max(10, BG_RPS * 2),
      maxVUs: Math.max(50, BG_RPS * 8),
      exec: 'lockscreen',
    },
    generate: {
      executor: 'ramping-vus',
      startTime: `${WARMUP_S}s`, // 먼저 생성 없는 기준선을 2분 잰다
      startVUs: LEVELS[0],
      stages: LADDER,
      gracefulRampDown: '5m',
      exec: 'generate',
    },
  },
  setupTimeout: '5m',
  thresholds: breakThresholds('lockscreen'),
};

export async function setup() {
  return loginMembers(LOGIN_USERS);
}

export function lockscreen(members) {
  const m = members[exec.scenario.iterationInTest % members.length];
  const headers = jsonHeaders(m.access);
  check(http.get(`${base()}/api/reviews/today`, { headers, tags: { api: 'reviews_today' } }),
    { 'today 200': (r) => r.status === 200 });
  check(http.get(`${base()}/api/reviews/practice`, { headers, tags: { api: 'reviews_practice' } }),
    { 'practice 200': (r) => r.status === 200 });
}

export function generate(members) {
  // 동기화와 다른 회원대(뒤에서부터)를 써서 같은 회원의 캐시·락이 섞이지 않게
  const m = members[members.length - ((__VU - 1) % members.length) - 1];
  generateOnce(m, exec.scenario.iterationInTest);
}
