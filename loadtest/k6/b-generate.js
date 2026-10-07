// B PDF 생성 동시 수 계단 (DEV-524)
//
// 운영 생성 입력의 97%가 PDF이고, 운영 CPU 100% 구간이 요청량과 무관하게 나타났다(2026-10-06) — 생성이 가장 먼저 터질 후보.
// 동시에 진행 중인 생성 수를 계단으로 올린다: VU 하나 = 생성을 끝없이 반복하는 사용자 한 명(닫힌 모델).
// PDF 슬라이스·렌더·파싱(CPU)은 진짜고, LLM 응답 시간은 WireMock 목 지연이다(latency.json) — 생성 한계는 대략치로 읽는다.
//
// STEPS 는 동시 생성 수(기본 1,2,4,8,16), HOLD 기본 5m(생성 한 건이 수십 초~수 분이라 칸을 길게).
// 실행: ./ops/loadtest.sh run b-generate.js [-e SAMPLES=samples/a.pdf,samples/b.pdf] [-e STEPS=1,2,4] [--timeout-min 90]
import exec from 'k6/execution';
import { ladder, LOGIN_USERS, loginMembers, steps } from './lib/common.js';
import { generateOnce, generationThresholds } from './lib/generate.js';

const LEVELS = steps('1,2,4,8,16');

export const options = {
  scenarios: {
    generate: {
      executor: 'ramping-vus',
      startVUs: LEVELS[0],
      stages: ladder(LEVELS, '5m'),
      gracefulRampDown: '5m', // 내려갈 때 진행 중인 생성은 끝까지 본다
    },
  },
  setupTimeout: '5m',
  thresholds: generationThresholds(),
};

export async function setup() {
  return loginMembers(LOGIN_USERS);
}

export default function (members) {
  // VU 마다 다른 회원 — 크레딧(시드 1,000)·폴더가 한 회원에 몰리지 않게
  const m = members[(__VU - 1) % members.length];
  generateOnce(m, exec.scenario.iterationInTest);
}
