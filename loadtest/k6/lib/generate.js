// 퀴즈 생성 한 건 — 앱과 같은 순서(B·C 공용, DEV-524)
//   presign → S3 PUT(프리사인 URL) → complete → POST /api/reviews → GET /api/reviews/jobs/{id} 2초 폴링
// 앱 폴링: ReviewGenerationPipeline POLL_INTERVAL_MS 2초 × MAX_POLLS 150(5분) — 5분 안에 안 끝나면 앱은 실패로 보여 준다.
//
// env:
//   SAMPLES       생성에 올릴 파일, 쉼표 구분, 스크립트 폴더 기준, 각 항목 뒤 :가중치(기본 samples/sample.pdf).
//                 운영 입력의 97%가 PDF(평균 5.7MB, 2026-10-06) — samples/README.md 참고. 저장소에는 올리지 않는다.
//   IMAGE_RATIO   0~1, 이 비율만큼 source=image 로 보낸다(이미지 경로: 폴더 AI 제목 → Bedrock 목). 기본 0
//   GEN_TIMEOUT   초(기본 300 = 앱 폴링 한도)
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Rate, Trend } from 'k6/metrics';
import { base, jsonHeaders } from './common.js';

// SAMPLES: "samples/a.pdf:12,samples/b.pdf:3" — 뒤의 숫자는 가중치(생략 1). 100건 중 12건·3건 비율로 뽑는다.
// 기본 세트와 가중치는 samples/make-samples.py 가 운영 분포로 만든다(samples/manifest.json 의 SAMPLES 문자열).
// open() 은 init 단계에서만, 경로는 이 모듈(lib/) 기준이라 한 단계 올라간다. 파일은 가중치와 무관하게 한 번만 읽는다.
const SAMPLE_SPECS = (__ENV.SAMPLES || 'samples/sample.pdf').split(',').filter(Boolean).map((spec) => {
  const m = /^(.*?)(?::(\d+))?$/.exec(spec.trim());
  return { path: m[1], weight: Math.max(1, parseInt(m[2] || '1', 10)) };
});
const SAMPLES = SAMPLE_SPECS.map((sp) => ({ name: sp.path.split('/').pop(), bytes: open(`../${sp.path}`, 'b') }));
// 가중치만큼 인덱스를 늘어놓고 seq 로 돌아가며 고른다 → 100건마다 정확히 가중치 비율
const WEIGHTED = [];
SAMPLE_SPECS.forEach((sp, i) => {
  for (let k = 0; k < sp.weight; k += 1) {
    WEIGHTED.push(i);
  }
});
const IMAGE_RATIO = parseFloat(__ENV.IMAGE_RATIO || '0');
const TIMEOUT_S = parseInt(__ENV.GEN_TIMEOUT || '300', 10);
const POLL_S = 2;

export const generationSeconds = new Trend('generation_seconds', false);
export const generationSuccess = new Rate('generation_success');

const ok2xx = (r) => r.status >= 200 && r.status < 300;
const FAIL_BACKOFF_S = 5;

/** 실패를 기록하고 잠깐 쉰다 — 안 쉬면 실패한 VU 가 곧바로 다음 반복을 돌아 초당 수백 건을 쏜다(로컬 검증에서 실제로 났다). */
function fail() {
  generationSuccess.add(false);
  sleep(FAIL_BACKOFF_S);
}

const contentType = (name) => (name.toLowerCase().endsWith('.pdf') ? 'application/pdf'
  : name.toLowerCase().endsWith('.md') ? 'text/markdown' : 'application/octet-stream');

/** 한 건 생성하고 성공 여부를 기록한다. seq 로 샘플·이미지 여부를 고른다. */
export function generateOnce(member, seq) {
  const sample = SAMPLES[WEIGHTED[seq % WEIGHTED.length]];
  const headers = jsonHeaders(member.access);
  const type = contentType(sample.name);

  const presign = http.post(`${base()}/api/content/files/presign`,
    JSON.stringify({ fileName: sample.name, contentType: type, fileSize: sample.bytes.byteLength }),
    { headers, tags: { api: 'files_presign' } });
  if (!check(presign, { 'presign 2xx': ok2xx })) {
    fail();
    return;
  }
  const { contentId, uploadUrl } = presign.json();
  const put = http.put(uploadUrl, sample.bytes, { headers: { 'Content-Type': type }, tags: { api: 's3_put' } });
  if (!check(put, { 's3 put 2xx': ok2xx })) {
    fail();
    return;
  }
  const complete = http.post(`${base()}/api/content/files/${contentId}/complete`,
    JSON.stringify({ fileName: sample.name }), { headers, tags: { api: 'files_complete' } });
  if (!check(complete, { 'complete 2xx': ok2xx })) {
    fail();
    return;
  }

  const folder = { fileIds: [complete.json('fileId')] };
  if (IMAGE_RATIO > 0 && (seq % 100) < IMAGE_RATIO * 100) {
    folder.source = 'image';
  }
  const started = Date.now();
  // 생성 시작은 서버가 파일별 토큰을 동기로 재고(크레딧 계산) 답한다 — 20~30MB 스캔 PDF 가 겹치면 0.5 vCPU 에서 60초를 넘겨
  // k6 기본 타임아웃(60s)에 걸렸다(2026-10-08 B-3). START_TIMEOUT 으로 늘린다. 운영 앱 클라이언트 타임아웃과 비교할 것
  const start = http.post(`${base()}/api/reviews`, JSON.stringify({ folders: [folder] }),
    { headers, tags: { api: 'reviews_generate' }, timeout: __ENV.START_TIMEOUT || '180s' });
  if (!check(start, { 'generate 2xx': ok2xx })) {
    fail();
    return;
  }
  const jobId = start.json('jobs.0.jobId');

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
  console.warn(`생성 시간 초과 job=${jobId} (${TIMEOUT_S}s)`);
  fail();
}

/** 생성 "터짐" 판정 — 성공률 95% 미만이거나 완료 p95 가 앱 폴링 한도(5분)를 넘으면 멈춘다. */
export function generationThresholds() {
  return {
    // GEN_ABORT_DELAY: setup(로그인)까지 포함해 세므로 무거운 세트는 더 길게 — 첫 1건 실패로 멈추지 않게(2026-10-08 B-3)
    generation_success: [{ threshold: 'rate>0.95', abortOnFail: true, delayAbortEval: __ENV.GEN_ABORT_DELAY || '2m' }],
    generation_seconds: [{ threshold: `p(95)<${TIMEOUT_S}`, abortOnFail: true, delayAbortEval: __ENV.GEN_ABORT_DELAY || '2m' }],
  };
}
