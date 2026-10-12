// B-3 다중 파일 잡 생성 계단 — 잡 하나에 PDF 여러 개 (DEV-614, 2026-10-09 prod OOM 재현)
//
// 2026-10-09 23:34 KST prod OOM 은 한 회원이 스캔 PDF 3개(13.6·24.1·27.7MB)를 **한 잡**으로 보내,
// QuizGenerationService 가 파일 3개를 가상 스레드로 동시에 슬라이스·다운샘플·전사하다 힙 824MB 를 넘긴 것이다.
// b-generate.js 는 잡 하나에 파일 하나라 이 경로(한 잡 안의 파일 팬아웃)를 밟지 않는다 — 기존 스크립트는 그대로 두고 이 스크립트가 맡는다.
// 측정 목적은 "터지나"가 아니라 **동시 파일 수별 힙 피크**: loadtest 는 prod 기저(Old Gen 350~480MB)가 없으니
// Grafana 힙 패널의 피크를 읽어 기저를 더해 본다. 터짐 판정(성공률·완료 시간)은 b-generate.js 와 같다.
//
// 계단의 단위는 **동시 잡 수**(VU). 잡마다 FILES_PER_JOB 개 파일을 올리므로 동시 파일 수 = VU × FILES_PER_JOB.
// 파일은 FILES 목록을 잡마다 FILES_PER_JOB 개씩 돌아가며 고른다(가중치 없음 — 어느 조합이 몇 번 갔는지 로그로 남긴다).
//
// env:
//   FILES          쉼표 구분, 스크립트 폴더 기준 경로. 필수. 운영 래스터 세트는 samples/prod/manifest-stress.json 의 파일들
//                  (예: FILES=$(jq -r '.SAMPLES' manifest-stress.json | sed 's/:[0-9]*//g'))
//   FILES_PER_JOB  잡 하나에 넣을 파일 수(기본 3 = 사고 당시)
//   STEPS          동시 잡 수 계단(기본 1,2,3,4), HOLD 기본 3m, RAMP 30s
//   GEN_TIMEOUT    초(기본 300 = 앱 폴링 한도), START_TIMEOUT(기본 180s), GEN_ABORT_DELAY(기본 2m)
//   LOGIN_USERS    setup 에서 로그인할 활동 회원 수(VU 수 이상이면 충분)
// 실행: ./ops/loadtest.sh run b3-generate-multifile.js -e FILES=samples/prod/a.pdf,samples/prod/b.pdf,samples/prod/c.pdf \
//         -e FILES_PER_JOB=3 -e STEPS=1,2,3,4 -e HOLD=3m -e LOGIN_USERS=100 --timeout-min 30
import http from 'k6/http';
import { check, sleep } from 'k6';
import exec from 'k6/execution';
import { Rate, Trend } from 'k6/metrics';
import { base, jsonHeaders, ladder, LOGIN_USERS, loginMembers, steps } from './lib/common.js';

// open() 은 init 단계에서만 가능하고 경로는 이 파일 기준. 파일은 목록 순서대로 한 번만 읽는다(k6 는 VU 마다 복사하므로 FILES 총량 × VU 가 k6 메모리)
const FILE_PATHS = (__ENV.FILES || '').split(',').map((p) => p.trim()).filter(Boolean);
if (FILE_PATHS.length === 0) {
  throw new Error('FILES 가 없습니다 — -e FILES=samples/prod/a.pdf,samples/prod/b.pdf 로 올릴 PDF 를 지정하세요');
}
const FILES = FILE_PATHS.map((p) => ({ name: p.split('/').pop(), bytes: open(p, 'b') }));
const FILES_PER_JOB = Math.max(1, parseInt(__ENV.FILES_PER_JOB || '3', 10));
const TIMEOUT_S = parseInt(__ENV.GEN_TIMEOUT || '300', 10);
const POLL_S = 2;
const FAIL_BACKOFF_S = 5;
const LEVELS = steps('1,2,3,4');

// 이름을 b-generate.js 와 같게 둬 loadtest Grafana 의 생성 패널이 그대로 읽는다
export const generationSeconds = new Trend('generation_seconds', false);
export const generationSuccess = new Rate('generation_success');
// 잡 하나에 올라간 바이트 합(MB) — 힙 피크와 나란히 놓고 읽기 위해
export const jobMegabytes = new Trend('generation_job_megabytes', false);

export const options = {
  scenarios: {
    generate_multifile: {
      executor: 'ramping-vus',
      startVUs: LEVELS[0],
      stages: ladder(LEVELS, '3m'),
      gracefulRampDown: '5m', // 내려갈 때 진행 중인 잡은 끝까지 본다
    },
  },
  setupTimeout: '5m',
  thresholds: {
    // b-generate.js generationThresholds 와 같은 판정. 첫 잡이 무거워 실패해도 바로 멈추지 않게 평가를 늦춘다
    generation_success: [{ threshold: 'rate>0.95', abortOnFail: true, delayAbortEval: __ENV.GEN_ABORT_DELAY || '2m' }],
    generation_seconds: [{ threshold: `p(95)<${TIMEOUT_S}`, abortOnFail: true, delayAbortEval: __ENV.GEN_ABORT_DELAY || '2m' }],
  },
};

const ok2xx = (r) => r.status >= 200 && r.status < 300;

function fail() {
  generationSuccess.add(false);
  sleep(FAIL_BACKOFF_S);
}

/** 잡 seq 가 올릴 파일들 — 목록을 FILES_PER_JOB 개씩 이어서 돌린다. 목록이 짧으면 같은 파일이 한 잡에 두 번 들어갈 수 있다(별개 업로드라 서버는 다른 파일로 본다) */
export function pickFiles(seq, filesPerJob = FILES_PER_JOB, pool = FILES) {
  const out = [];
  for (let k = 0; k < filesPerJob; k += 1) {
    out.push(pool[(seq * filesPerJob + k) % pool.length]);
  }
  return out;
}

/** presign → S3 PUT → complete. 성공하면 fileId, 실패하면 null */
function upload(headers, file) {
  const presign = http.post(`${base()}/api/content/files/presign`,
    JSON.stringify({ fileName: file.name, contentType: 'application/pdf', fileSize: file.bytes.byteLength }),
    { headers, tags: { api: 'files_presign' } });
  if (!check(presign, { 'presign 2xx': ok2xx })) {
    return null;
  }
  const { contentId, uploadUrl } = presign.json();
  const put = http.put(uploadUrl, file.bytes, { headers: { 'Content-Type': 'application/pdf' }, tags: { api: 's3_put' } });
  if (!check(put, { 's3 put 2xx': ok2xx })) {
    return null;
  }
  const complete = http.post(`${base()}/api/content/files/${contentId}/complete`,
    JSON.stringify({ fileName: file.name }), { headers, tags: { api: 'files_complete' } });
  if (!check(complete, { 'complete 2xx': ok2xx })) {
    return null;
  }
  return complete.json('fileId');
}

export async function setup() {
  return loginMembers(LOGIN_USERS);
}

export default function (members) {
  // VU 마다 다른 회원 — 크레딧(시드 1,000)·폴더가 한 회원에 몰리지 않게
  const member = members[(__VU - 1) % members.length];
  const seq = exec.scenario.iterationInTest;
  const headers = jsonHeaders(member.access);
  const files = pickFiles(seq);

  // 앱처럼 파일을 차례로 올린 뒤 한 잡으로 묶는다 — 서버의 파일 팬아웃은 POST /api/reviews 뒤에 시작된다
  const fileIds = [];
  for (const file of files) {
    const fileId = upload(headers, file);
    if (!fileId) {
      fail();
      return;
    }
    fileIds.push(fileId);
  }
  const totalBytes = files.reduce((sum, f) => sum + f.bytes.byteLength, 0);
  jobMegabytes.add(totalBytes / 1048576);

  const started = Date.now();
  // 시작 응답은 파일별 토큰 계산(크레딧)을 동기로 한다 — 스캔 PDF 3개면 0.5 vCPU 에서 60초를 넘길 수 있어 타임아웃을 늘린다(b-generate.js 와 같음)
  const start = http.post(`${base()}/api/reviews`, JSON.stringify({ folders: [{ fileIds }] }),
    { headers, tags: { api: 'reviews_generate' }, timeout: __ENV.START_TIMEOUT || '180s' });
  if (!check(start, { 'generate 2xx': ok2xx })) {
    console.warn(`생성 시작 실패 status=${start.status} files=${files.map((f) => f.name).join(',')} ${start.body || ''}`.slice(0, 300));
    fail();
    return;
  }
  const jobId = start.json('jobs.0.jobId');
  console.log(`잡 시작 job=${jobId} files=${files.map((f) => f.name).join(',')} totalMB=${(totalBytes / 1048576).toFixed(1)}`);

  for (let polls = 0; polls * POLL_S < TIMEOUT_S; polls += 1) {
    sleep(POLL_S);
    const job = http.get(`${base()}/api/reviews/jobs/${jobId}`, { headers, tags: { api: 'reviews_job' } });
    if (job.status !== 200) {
      continue;
    }
    const status = job.json('status');
    if (status === 'SUCCEEDED' || status === 'FAILED') {
      generationSeconds.add((Date.now() - started) / 1000);
      generationSuccess.add(status === 'SUCCEEDED');
      if (status === 'FAILED') {
        console.warn(`생성 실패 job=${jobId} code=${job.json('failureCode')} ${job.json('errorMessage') || ''}`);
      }
      return;
    }
  }
  // OOM 뒤 generateAsync 가 join 에서 터지면 잡이 RUNNING 에 고착된다(2026-10-09 실측 추정) — 시간 초과가 그 신호다
  console.warn(`생성 시간 초과 job=${jobId} (${TIMEOUT_S}s) files=${files.map((f) => f.name).join(',')}`);
  fail();
}
