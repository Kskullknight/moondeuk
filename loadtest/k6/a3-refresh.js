// A-3 토큰 갱신 계단 (DEV-524)
//
// POST /api/auth/refresh — 액세스 토큰이 15분 만료라 활동 사용자마다 시간당 몇 번씩 부른다.
// refresh_token 조회·DELETE → 액세스 토큰 RS256 서명 + 새 refresh_token INSERT. 0.5 vCPU 에서 CPU 를 쓰는 경로.
//
// 갱신은 refresh 토큰을 회전한다(옛 토큰 삭제, TokenService.rotate) — 한 회원의 토큰을 두 VU 가 쓰면 409/401 이 난다.
// 그래서 VU 하나가 회원 하나를 맡고(VU 번호 = 회원 순번) 받은 새 토큰을 VU 안에 들고 다닌다. maxVUs ≤ 로그인 수.
//
// STEPS 는 초당 요청 수(기본 5,10,20,40,80).
// 실행: ./ops/loadtest.sh run a3-refresh.js [--direct] [-e STEPS=...]
import http from 'k6/http';
import { check } from 'k6';
import { base, breakThresholds, jsonHeaders, ladder, LOGIN_USERS, loginMembers, steps } from './lib/common.js';

const RATES = steps('5,10,20,40,80');
const PEAK = RATES[RATES.length - 1];
const VUS = Math.min(LOGIN_USERS, Math.max(100, PEAK * 4));

export const options = {
  scenarios: {
    refresh: {
      executor: 'ramping-arrival-rate',
      startRate: RATES[0],
      timeUnit: '1s',
      preAllocatedVUs: Math.min(VUS, Math.max(20, PEAK)),
      maxVUs: VUS,
      stages: ladder(RATES),
    },
  },
  setupTimeout: '5m',
  thresholds: breakThresholds('refresh'),
};

export async function setup() {
  return loginMembers(LOGIN_USERS);
}

let refreshToken = null; // VU 마다 따로 — 이 VU 가 맡은 회원의 최신 refresh 토큰

export default function (members) {
  if (refreshToken === null) {
    refreshToken = members[(__VU - 1) % members.length].refresh;
  }
  const res = http.post(`${base()}/api/auth/refresh`, JSON.stringify({ refreshToken }),
    { headers: jsonHeaders(), tags: { api: 'auth_refresh' } });
  const ok = check(res, { 'refresh 200': (r) => r.status === 200 });
  if (ok) {
    refreshToken = res.json('refreshToken');
  }
}
