// 부하테스트 k6 공용 — 시드 회원 로그인, 대상 주소, 계단 단계, "터짐" 판정 (DEV-524)
//
// moondeuk-infra `./ops/loadtest.sh run <스크립트> [--direct] [-e KEY=VAL]` 이 넘기는 env:
//   TARGET_URLS      쉼표 구분. 기본은 내부 ALB, --direct 면 태스크 IP:8080 들(요청마다 돌아가며)
//   GOOGLE_KEY_FILE  가짜 구글 서명 키(PKCS#8 PEM) — 앱은 이 키의 공개키를 목 JWKS 로 받는다
//   GOOGLE_KID       그 키의 kid,  GOOGLE_AUD  토큰 aud(앱 GOOGLE_WEB_CLIENT_ID 와 같아야 한다)
//   TERMS_VERSION    약관 버전(로그인 요청에 넣는다)
// 스크립트가 따로 읽는 env:
//   SEED_USERS       prepare --seed-users 와 같은 값(기본 10000). 활동 회원 = SEED_USERS / 10
//   LOGIN_USERS      setup 에서 로그인할 활동 회원 수(기본 = 활동 회원 전부)
//   STEPS            계단 값 쉼표 구분(스크립트마다 기본값·단위가 다르다)
//   HOLD / RAMP      계단 한 칸 유지 시간 / 다음 칸까지 올리는 시간(기본 3m / 30s)
//
// 시드 약속(moondeuk-api loadtest/seed, README): 활동 회원 n 의 구글 sub = loadtest-user-<6자리 n>,
// 회원 ID a0000000-0000-4000-8000-<n 16진수 12자리>, 퀴즈 ID c0000000-0000-4000-8000-<(n·1024 + i) 16진수 12자리>.
import http from 'k6/http';
import encoding from 'k6/encoding';
import exec from 'k6/execution';

export const SEED_USERS = parseInt(__ENV.SEED_USERS || '10000', 10);
export const ACTIVE_USERS = Math.floor(SEED_USERS / 10);
export const LOGIN_USERS = Math.min(parseInt(__ENV.LOGIN_USERS || String(ACTIVE_USERS), 10), ACTIVE_USERS);

const TARGETS = (__ENV.TARGET_URLS || 'http://localhost:8080').split(',').filter(Boolean);
const KEY_PEM = __ENV.GOOGLE_KEY_FILE ? open(__ENV.GOOGLE_KEY_FILE) : '';
const AUD = __ENV.GOOGLE_AUD || 'loadtest.apps.googleusercontent.com';
const TERMS = __ENV.TERMS_VERSION || '2026-08-28';

/** 요청마다 대상을 돌아가며 고른다(--direct 면 태스크 2개에 고르게). */
export function base() {
  return TARGETS[exec.scenario.iterationInTest % TARGETS.length];
}

export function jsonHeaders(token) {
  const h = { 'Content-Type': 'application/json' };
  if (token) {
    h.Authorization = `Bearer ${token}`;
  }
  return h;
}

// --- 시드 회원 -------------------------------------------------------------------------------------
const hex12 = (v) => v.toString(16).padStart(12, '0');
export const pad6 = (n) => String(n).padStart(6, '0');
export const memberId = (n) => `a0000000-0000-4000-8000-${hex12(n)}`;
export const quizId = (n, i) => `c0000000-0000-4000-8000-${hex12(n * 1024 + i)}`;
export const memberEmail = (n) => `lt${n}@loadtest.example.com`;

/** 활동 회원 n 의 오늘 채점 가능 카드 수 — 시드의 등급(n mod 20)과 같아야 한다. 0 … 수-1 번 퀴즈가 그 카드다. */
export function dueCount(n) {
  const r = n % 20;
  if (r < 14) {
    return 40;
  }
  return r < 19 ? 60 : 100;
}

// --- 가짜 구글 ID 토큰 → 앱 로그인 ------------------------------------------------------------------
let signingKey = null;

async function key() {
  if (!signingKey) {
    if (!KEY_PEM) {
      throw new Error('GOOGLE_KEY_FILE 이 없습니다 — ./ops/loadtest.sh run 으로 실행하세요');
    }
    const der = encoding.b64decode(KEY_PEM.replace(/-----[^-]+-----/g, '').replace(/\s+/g, ''), 'std');
    signingKey = await crypto.subtle.importKey('pkcs8', der, { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' },
      false, ['sign']);
  }
  return signingKey;
}

const b64url = (s) => encoding.b64encode(s, 'rawurl');

/** 앱 GoogleIdTokenVerifier 를 통과하는 토큰: iss·aud·exp·email·email_verified(불리언). email 은 시드와 같게 둬 로그인 때 UPDATE 를 막는다. */
export async function googleIdToken(n) {
  const now = Math.floor(Date.now() / 1000);
  const header = b64url(JSON.stringify({ alg: 'RS256', typ: 'JWT', kid: __ENV.GOOGLE_KID || '' }));
  const payload = b64url(JSON.stringify({
    iss: 'https://accounts.google.com', aud: AUD, sub: `loadtest-user-${pad6(n)}`, iat: now, exp: now + 3600,
    email: memberEmail(n), email_verified: true,
  }));
  const input = `${header}.${payload}`;
  const bytes = new Uint8Array(input.length); // base64url 이라 ASCII 뿐 — k6(goja)는 Uint8Array.from(문자열) 을 못 쓴다
  for (let i = 0; i < input.length; i += 1) {
    bytes[i] = input.charCodeAt(i);
  }
  const sig = await crypto.subtle.sign('RSASSA-PKCS1-v1_5', await key(), bytes);
  return `${input}.${b64url(sig)}`;
}

/**
 * 활동 회원 1 … count 를 로그인해 [{n, access, refresh}] 를 돌려준다(setup 에서 쓴다 — 측정 구간 밖).
 * 50명씩 묶어 병렬로 보낸다. 실패한 회원은 빼고, 절반 넘게 실패하면 런을 멈춘다.
 */
export async function loginMembers(count) {
  const out = [];
  for (let start = 1; start <= count; start += 50) {
    const batch = [];
    for (let n = start; n < Math.min(start + 50, count + 1); n += 1) {
      batch.push([n, await googleIdToken(n)]);
    }
    const res = http.batch(batch.map(([, idToken]) => ['POST', `${TARGETS[0]}/api/auth/google`,
      JSON.stringify({ idToken, agreedTermsVersion: TERMS }), { headers: jsonHeaders(), tags: { api: 'login' } }]));
    res.forEach((r, i) => {
      if (r.status === 200) {
        const body = r.json();
        out.push({ n: batch[i][0], access: body.accessToken, refresh: body.refreshToken });
      }
    });
  }
  if (out.length < count / 2) {
    exec.test.abort(`로그인 실패가 많습니다: ${out.length}/${count} — 목 JWKS·GOOGLE_AUD·시드를 확인하세요`);
  }
  console.log(`setup: 활동 회원 ${out.length}/${count}명 로그인`);
  return out;
}

// --- 계단 ------------------------------------------------------------------------------------------
export function steps(defaults) {
  return (__ENV.STEPS || defaults).split(',').map((v) => parseInt(v.trim(), 10)).filter((v) => v > 0);
}

/** 계단 단계: 첫 칸 유지 → (올림 → 유지) 반복. ramping-arrival-rate·ramping-vus 둘 다 같은 모양이다. HOLD env 가 우선. */
export function ladder(values, defaultHold = '3m') {
  const hold = __ENV.HOLD || defaultHold;
  const ramp = __ENV.RAMP || '30s';
  const out = [{ target: values[0], duration: hold }];
  values.slice(1).forEach((v) => out.push({ target: v, duration: ramp }, { target: v, duration: hold }));
  return out;
}

/**
 * "터졌다" 판정 — 이 시나리오 요청의 p95 > 1초 또는 실패율 > 1% 면 런을 멈춘다(설계 2026-10-07).
 * 계단 초반의 잡음으로 멈추지 않게 판정은 ABORT_DELAY(기본 30초) 늦게 시작한다. setup(로그인) 요청은 시나리오 태그가 없어 빠진다.
 * 주의: 이 지연은 setup 을 포함한 테스트 시작부터 센다 — 로그인 1,000명이 35초 걸리면 30초는 이미 지나 있어 첫 계단의
 * 콜드 JIT 요청(1.7초)만으로 멈춘다(2026-10-08 2차 런 A-1·A-3). 첫 칸이 높으면 ABORT_DELAY=90s 와 워밍업 칸을 같이 준다.
 */
export function breakThresholds(scenario) {
  const delay = __ENV.ABORT_DELAY || '30s';
  return {
    [`http_req_duration{scenario:${scenario}}`]: [{ threshold: 'p(95)<1000', abortOnFail: true, delayAbortEval: delay }],
    [`http_req_failed{scenario:${scenario}}`]: [{ threshold: 'rate<0.01', abortOnFail: true, delayAbortEval: delay }],
  };
}
