/* 문득 개발자 콘솔 — 워크벤치 탭 (구 /workbench/index.html 이식 — 청킹 파이프라인 비교, DEV-442 · 실행 슬롯·채점 DEV-417).
 * 이 IIFE는 #tab-workbench 안의 DOM만 만지고, 로그인·토큰·설정·실행 결과·폴링 타이머·로그는 전부 이 클로저 안에 산다(다른 탭과 공유 0).
 *
 * 경로: GET /api/dev/config · GET /api/dev/workbench/files?fileType=MD · POST /api/dev/workbench/runs
 *       · GET /api/dev/workbench/runs/{runId}(RUNNING 동안 2초 폴링) · PUT …/runs/{runId}/grades · POST …/runs/{runId}/costs
 * 실행 단위는 슬롯(파이프라인 + 옵션, 최대 4개) — 같은 파이프라인을 다른 옵션으로 여러 번 넣을 수 있고 전부 병렬로 돈다.
 * 요청 body: { fileId, summaryModelId, generationModelId, totalBudget?, split?, slots: [{pipeline, options}] }
 * api(): createApiClient.call(절대 throw 안 함) 위에 구 페이지 의미를 얹는다 —
 *        non-2xx는 throw, 401은 자동 로그아웃, 403 TERMS_NOT_AGREED는 약관 동의 후 1회 재시도.
 * localStorage: dev.workbench.tokens({accessToken, refreshToken}) · dev.workbench.model · dev.workbench.genModel
 *               · dev.workbench.slots · dev.workbench.split · dev.workbench.budget
 */
(function () {
  "use strict";
  const section = document.getElementById("tab-workbench");
  const $ = id => section.querySelector("#wb-" + id);
  const client = window.createApiClient({ storageKey: "dev.workbench.tokens", logEl: $("log") });
  const loggedIn = () => !!client.getTokens()?.accessToken;
  const PREF = { model: "dev.workbench.model", genModel: "dev.workbench.genModel", slots: "dev.workbench.slots",
                 split: "dev.workbench.split", budget: "dev.workbench.budget" };

  let config = null;   // /api/dev/config 응답 (첫 표시 때 1회)
  let run = null;      // 마지막 실행 결과 (폴링·costs·grades로 갱신)
  let timer = null;    // 폴링 타이머

  const COLORS = { baseline: "var(--p-baseline)", refine: "var(--p-refine)", semantic: "var(--p-semantic)", cluster: "var(--p-cluster)" };
  const colorOf = id => COLORS[id] || "var(--p-other)";
  const dot = id => `<span class="dot" style="background:${colorOf(id)}"></span>`;

  /* ---------- 공용 ---------- */
  function esc(s) { return String(s ?? "").replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]); }
  function num(v) { return v == null ? "–" : Number(v).toFixed(3); }
  function setBadge(id, text, cls) { const b = $(id); b.textContent = text; b.className = "badge" + (cls ? " " + cls : ""); }
  function showErr(id, msg) { const el = $(id); el.textContent = msg || ""; el.hidden = !msg; }
  function pref(key) { try { return localStorage.getItem(key); } catch (e) { return null; } }
  function setPref(key, v) { try { localStorage.setItem(key, v); } catch (e) { /* 저장 불가 환경 — 무시 */ } }
  $("btnClearLog").onclick = () => { $("log").innerHTML = '<p class="muted">아직 요청 없음</p>'; };
  $("origin").textContent = location.origin;

  /* ---------- API (구 페이지 api() 의미) ---------- */
  // 원 응답 {status, json, text}을 돌려준다. 401이면 자동 로그아웃, 403 TERMS_NOT_AGREED면 동의 후 1회 재시도.
  async function request(method, path, body, { auth = true, quiet = false, retried = false } = {}) {
    const r = await client.call(method, path, body, { auth, quiet });
    if (r.status === 401 && auth && loggedIn()) {
      logout({ remote: false });
      throw new Error("세션이 만료됐습니다. 다시 로그인하세요.");
    }
    if (r.status >= 200 && r.status < 300) return r;
    if (r.status === 403 && r.json?.code === "TERMS_NOT_AGREED" && !retried) {
      await agreeTerms();
      return request(method, path, body, { auth, quiet, retried: true });
    }
    const err = new Error(r.json?.detail || r.json?.title || r.json?.code
      || (r.status ? r.status + " 오류" : "네트워크 오류: " + r.text));
    err.status = r.status; err.body = r.json;
    throw err;
  }
  async function api(method, path, body, opts) { return (await request(method, path, body, opts)).json; }
  async function agreeTerms() {
    const terms = await api("GET", "/api/members/me/terms", undefined, { retried: true });
    await api("POST", "/api/members/me/terms/agree", { termsVersion: terms.currentVersion }, { retried: true });
  }

  /* ---------- 로그인 (탭 독립) ---------- */
  function decodeSub(t) { try { return JSON.parse(atob(t.split(".")[1].replace(/-/g, "+").replace(/_/g, "/"))).sub; } catch (e) { return "?"; } }
  function renderLogin() {
    const li = loggedIn();
    $("btnLogout").disabled = !li;
    $("who").textContent = li ? "memberId " + decodeSub(client.getTokens().accessToken) : "";
    setBadge("sLogin", li ? "로그인됨" : "미완료", li ? "ok" : "");
    $("form").hidden = !li;
    if (!li) { $("status").hidden = true; $("compare").hidden = true; }
  }

  // 신규 가입은 현재 약관 버전을 요청에 실어야 회원이 생성된다(428 TERMS_AGREEMENT_REQUIRED → currentVersion으로 1회 재요청).
  async function googleLogin(idToken) {
    let r = await client.call("POST", "/api/auth/google", { idToken }, { auth: false });
    if (r.status === 428 && r.json?.currentVersion) {
      r = await client.call("POST", "/api/auth/google", { idToken, agreedTermsVersion: r.json.currentVersion }, { auth: false });
    }
    if (r.status !== 200 || !r.json?.accessToken) throw new Error("로그인 실패 " + (r.status || "네트워크 오류") + " — 로그 참고");
    return r.json;
  }
  async function onIdToken(credential) {
    showErr("loginErr", "");
    try {
      const login = await googleLogin(credential);
      client.setTokens({ accessToken: login.accessToken, refreshToken: login.refreshToken });
      if (!login.termsAgreed) await agreeTerms();
      renderLogin();
      loadFiles();
    } catch (e) { showErr("loginErr", e.message); setBadge("sLogin", "실패", "err"); }
  }
  async function logout({ remote = true } = {}) {
    clearTimeout(timer);
    const t = client.getTokens();
    if (remote && t?.refreshToken) await client.call("POST", "/api/auth/logout", { refreshToken: t.refreshToken });
    client.clear();
    renderLogin();
  }
  $("btnLogout").onclick = () => logout();

  // 설정은 첫 표시 때 1회(파이프라인 팔레트·모델 드롭다운을 채움) — 이 탭이 보일 때마다 GIS 버튼을 자기 컨테이너에 재마운트한다(auth.js 주석 참고).
  async function mountLogin() {
    if (!config) {
      const r = await client.call("GET", "/api/dev/config", undefined, { auth: false, quiet: true });
      if (r.status !== 200 || !r.json?.googleClientId) { $("gsi").textContent = "설정 조회 실패 " + r.status + " — 게이트(app.dev-api.enabled) 확인"; return; }
      config = r.json;
      renderPipelines(config.pipelines || []);
      renderModels(config);
    }
    window.mountGoogleLogin({ clientId: config.googleClientId, container: $("gsi"), onIdToken });
  }
  document.addEventListener("dev:tab-shown", e => { if (e.detail?.tab === "workbench") mountLogin(); });

  /* ---------- 파이프라인 스펙 ---------- */
  // 파이프라인 카드 — 설명과 옵션 정의. 등록만 되고 여기 없는 파이프라인은 설명 없이 "슬롯에 추가"만 나온다.
  // 옵션 key는 슬롯 options[key]로 그대로 서버에 전달된다 (type: number | bool | select).
  const PIPELINE_SPECS = {
    baseline: {
      desc: "문서 통째로 1회 생성(프로덕션 v4 + 예산 문항 수 지시). 요약 모델 미사용",
      opts: [] },
    refine: {
      desc: "롤링 요약 + α 임계로 순서대로 경계 판정(DEV-415). 요약 모델 사용. 예산은 세그먼트 중요도 비율로 배분",
      opts: [{ key: "boundaryAlpha", label: "경계 α", type: "number", ph: "0.75", step: "0.05", hint: "sim < α×기준선이면 경계" },
             { key: "minSegmentChunks", label: "최소 세그먼트 청크", type: "number", ph: "2" }] },
    semantic: {
      desc: "인접 청크 임베딩 거리로 경계 판정(LLM 0회). 요약 모델 사용. 예산은 세그먼트 중요도 비율로 배분",
      opts: [{ key: "targetChars", label: "목표 세그먼트(자)", type: "number", ph: "10000" },
             { key: "maxChars", label: "최대(자)", type: "number", ph: "20000" },
             { key: "minChars", label: "최소(자)", type: "number", ph: "2000" }] },
    cluster: {
      desc: "응집형/Leiden 클러스터링(순서 무관) → 클러스터마다 원문으로 생성(DEV-417). k 결정이 LLM 개념 수면 문서 전문 추출 1회(크기 제한 있음), 급증점·Leiden이면 요약 모델의 청크 그룹 요약으로 학습 목표만 만들어 크기 제한 없음. k ≤ 예산÷클러스터당 문항",
      opts: [{ key: "kMethod", label: "클러스터 수 k 결정", type: "select", def: "concepts", choices: [["concepts", "LLM 개념 수 (채택)"], ["dendrogram", "덴드로그램 급증점"], ["leiden", "kNN + Leiden"]] },
             { key: "leidenResolution", label: "Leiden 해상도", type: "number", ph: "1.0", step: "0.1", hint: "높일수록 잘게 (Leiden만)" },
             { key: "leidenNeighbors", label: "Leiden 이웃 수", type: "number", ph: "10", hint: "줄일수록 잘게 (Leiden만)" },
             { key: "quizzesPerCluster", label: "클러스터당 문항", type: "number", ph: "1" }] },
  };

  /* ---------- 파이프라인 팔레트 + 실행 슬롯 ---------- */
  const MAX_SLOTS = 4;
  let slots = [];
  try { slots = JSON.parse(pref(PREF.slots) || "[]"); if (!Array.isArray(slots)) slots = []; } catch (e) { slots = []; }

  function renderPipelines(ids) {
    $("pipelines").innerHTML = ids.map(id => {
      const spec = PIPELINE_SPECS[id] || { desc: "(설명 없음 — 새로 등록된 파이프라인)", opts: [] };
      return `<div class="pcard"><div class="head">${dot(id)}${esc(id)}</div><div class="desc">${esc(spec.desc)}</div><button data-add="${esc(id)}">슬롯에 추가</button></div>`;
    }).join("") || '<span class="muted">(설정 pipelines 비어 있음)</span>';
    section.querySelectorAll("#wb-pipelines [data-add]").forEach(b => b.onclick = () => {
      if (slots.length >= MAX_SLOTS) return;
      slots.push({ pipeline: b.dataset.add, options: {} });
      saveSlots(); renderSlots();
    });
    // 등록에서 사라진 파이프라인의 슬롯은 버린다
    slots = slots.filter(sl => ids.includes(sl.pipeline));
    renderSlots();
  }
  // 슬롯 키 미리보기 — 서버와 같은 규칙(한 번이면 id, 여러 번이면 id#n)
  function slotKeys() {
    const total = {}; slots.forEach(sl => total[sl.pipeline] = (total[sl.pipeline] || 0) + 1);
    const seen = {};
    return slots.map(sl => { seen[sl.pipeline] = (seen[sl.pipeline] || 0) + 1; return total[sl.pipeline] === 1 ? sl.pipeline : `${sl.pipeline}#${seen[sl.pipeline]}`; });
  }
  // 슬롯 카드 안의 옵션 입력 — 값은 slots[i].options에서 채우고, 바꾸면 바로 반영
  function slotOptionField(i, o, value) {
    const has = value !== undefined && value !== "";
    const attrs = `data-slot="${i}" data-key="${esc(o.key)}" data-type="${o.type}"`;
    if (o.type === "bool") return `<label><span class="k">${esc(o.label)}</span><input type="checkbox" ${attrs} data-def="${o.def}" ${(has ? value : o.def) ? "checked" : ""}></label>`;
    if (o.type === "select") return `<label><span class="k">${esc(o.label)}</span><select ${attrs} data-def="${esc(o.def)}">${o.choices.map(([v, t]) => `<option value="${esc(v)}"${(has ? value : o.def) === v ? " selected" : ""}>${esc(t)}</option>`).join("")}</select></label>`;
    return `<label><span class="k">${esc(o.label)}${o.hint ? ` <span class="hint">${esc(o.hint)}</span>` : ""}</span><input type="number" ${attrs} placeholder="${esc(o.ph || "")} (기본)"${o.step ? ` step="${o.step}"` : ""} value="${has ? esc(value) : ""}"></label>`;
  }
  function renderSlots() {
    const keys = slotKeys();
    $("slots").innerHTML = slots.length
      ? slots.map((sl, i) => {
          const spec = PIPELINE_SPECS[sl.pipeline] || { opts: [] };
          const opts = spec.opts.length ? spec.opts.map(o => slotOptionField(i, o, (sl.options || {})[o.key])).join("") : '<div class="hint">옵션 없음</div>';
          return `<div class="slot"><div class="head">${dot(sl.pipeline)}<span class="key">${esc(keys[i])}</span><span class="grow"></span><button class="small" data-remove="${i}">삭제</button></div><div class="opts">${opts}</div></div>`;
        }).join("")
      : '<div class="slot empty">슬롯이 비어 있습니다 — 위 파이프라인에서 "슬롯에 추가"를 누르세요</div>';
    section.querySelectorAll("#wb-slots [data-remove]").forEach(b => b.onclick = () => { slots.splice(+b.dataset.remove, 1); saveSlots(); renderSlots(); });
    section.querySelectorAll("#wb-slots [data-slot]").forEach(el => el.onchange = () => { readSlotOptions(); saveSlots(); });
    section.querySelectorAll("#wb-pipelines [data-add]").forEach(b => b.disabled = slots.length >= MAX_SLOTS);
    $("runHint").textContent = slots.length ? `슬롯 ${slots.length}개를 병렬 실행합니다` : "";
  }
  // 슬롯 카드 입력 → slots[i].options (비어 있거나 기본값과 같으면 생략)
  function readSlotOptions() {
    slots.forEach(sl => sl.options = {});
    section.querySelectorAll("#wb-slots [data-slot]").forEach(el => {
      const i = +el.dataset.slot, key = el.dataset.key, type = el.dataset.type;
      let value;
      if (type === "bool") { value = el.checked; if (String(value) === el.dataset.def) return; }
      else if (type === "select") { value = el.value; if (value === el.dataset.def) return; }
      else { if (el.value === "") return; value = +el.value; }
      slots[i].options[key] = value;
    });
  }
  function saveSlots() { setPref(PREF.slots, JSON.stringify(slots)); }

  /* ---------- 공통 조건 · 청킹 ---------- */
  const setSplit = (min, max, force) => { $("spMin").value = min; $("spMax").value = max; $("spForce").value = force; };
  $("presetDefault").onclick = () => setSplit(300, 3000, 100);
  $("presetRecipe").onclick = () => setSplit(500, 3000, 150);
  function renderModels(c) {
    const opt = (v, selected) => `<option value="${esc(v)}"${selected ? " selected" : ""}>${esc(v)}</option>`;
    const summaries = c.summaryModels || [];
    const savedSummary = pref(PREF.model) || summaries[0];
    $("model").innerHTML = summaries.map(v => opt(v, v === savedSummary)).join("")
      || '<option value="">(설정 summaryModels 비어 있음)</option>';
    const gensRaw = c.generationModels || [];
    const gens = !c.defaultGenerationModel || gensRaw.includes(c.defaultGenerationModel) ? gensRaw : [c.defaultGenerationModel, ...gensRaw];
    const savedGen = pref(PREF.genModel) || c.defaultGenerationModel;
    $("genModel").innerHTML = gens.map(v => opt(v, v === savedGen)).join("");
    try {
      const s = JSON.parse(pref(PREF.split) || "{}");
      $("spMin").value = s.minChars || ""; $("spMax").value = s.maxChars || ""; $("spForce").value = s.forceMergeChars || "";
    } catch (e) { /* 손상된 저장값 — 기본값 */ }
    $("budget").value = pref(PREF.budget) || "";
  }
  async function loadFiles() {
    showErr("formErr", "");
    setBadge("sFiles", "조회 중…", "wait");
    try {
      const { files } = await api("GET", "/api/dev/workbench/files?fileType=MD");
      $("file").innerHTML = files.length
        ? files.map(f => `<option value="${esc(f.fileId)}">${esc(f.name)} · ${(f.fileSize / 1024).toFixed(1)}KB · ${esc((f.createdAt || "").slice(0, 10))}</option>`).join("")
        : '<option value="">(마크다운 파일 없음 — 앱 흐름 탭 4단계나 앱에서 업로드/노션 연동 후 새로고침)</option>';
      setBadge("sFiles", `MD · ${files.length}개`, "ok");
    } catch (e) { setBadge("sFiles", "실패", "err"); showErr("formErr", e.message); }
  }
  $("btnFiles").onclick = loadFiles;

  /* ---------- 실행 ---------- */
  $("btnRun").onclick = async () => {
    showErr("formErr", "");
    const fileId = $("file").value;
    const summaryModelId = $("model").value;
    const generationModelId = $("genModel").value;
    if (!fileId) return showErr("formErr", "파일을 선택하세요");
    if (!slots.length) return showErr("formErr", "슬롯을 하나 이상 추가하세요");
    readSlotOptions(); saveSlots();
    if (!summaryModelId) return showErr("formErr", "요약 모델을 선택하세요");
    setPref(PREF.model, summaryModelId);
    setPref(PREF.genModel, generationModelId);
    const body = { fileId, summaryModelId, generationModelId, slots: slots.map(sl => ({ pipeline: sl.pipeline, options: sl.options || {} })) };
    if ($("budget").value) body.totalBudget = +$("budget").value;
    setPref(PREF.budget, $("budget").value);
    const split = {};
    if ($("spMin").value) split.minChars = +$("spMin").value;
    if ($("spMax").value) split.maxChars = +$("spMax").value;
    if ($("spForce").value) split.forceMergeChars = +$("spForce").value;
    if (Object.keys(split).length) body.split = split;
    setPref(PREF.split, JSON.stringify(split));
    try {
      $("btnRun").disabled = true;
      const started = await api("POST", "/api/dev/workbench/runs", body);
      $("compare").hidden = true; $("status").hidden = false;
      $("runId").textContent = started.runId;
      poll(started.runId);
    } catch (e) { showErr("formErr", e.message); $("btnRun").disabled = false; }
  };

  /* ---------- 폴링 (RUNNING 동안 2초) ---------- */
  // 폴링 응답은 로그에 쌓지 않고(2초마다 한 줄씩 늘어남), 끝난 시점의 마지막 응답만 로그에 남긴다.
  async function poll(runId) {
    clearTimeout(timer);
    const path = "/api/dev/workbench/runs/" + encodeURIComponent(runId);
    try {
      const t0 = performance.now();
      const r = await request("GET", path, undefined, { quiet: true });
      run = r.json;
      renderStatus(run);
      if (run.status === "RUNNING") { timer = setTimeout(() => poll(runId), 2000); return; }
      client.log({ method: "GET", path, status: r.status, ms: Math.round(performance.now() - t0), resText: r.text });
      $("btnRun").disabled = false;
      if (run.status === "FAILED") showErr("runErr", "실행 실패: " + run.error);
      renderCompare(run);
    } catch (e) { showErr("runErr", e.message); $("btnRun").disabled = false; }
  }

  // 파이프라인의 모든 옵션을 실제 적용값으로 — 지정하지 않은 것은 기본값에 (기본) 표기
  function optionLines(pipeline, options) {
    const spec = PIPELINE_SPECS[pipeline];
    if (!spec) return Object.entries(options || {}).map(([k, v]) => ({ label: k, text: String(v), isDefault: false }));
    const lines = spec.opts.map(o => {
      const has = options && options[o.key] !== undefined && options[o.key] !== "";
      const v = has ? options[o.key] : (o.type === "number" ? o.ph : o.def);
      const text = o.type === "select" ? ((o.choices.find(([cv]) => cv === v) || [v, v])[1]) : (o.type === "bool" ? (v ? "켬" : "끔") : String(v));
      return { label: o.label, text, isDefault: !has };
    });
    // 스펙에 없는 옵션(API로만 지정)도 보여준다
    Object.entries(options || {}).filter(([k]) => !spec.opts.some(o => o.key === k))
      .forEach(([k, v]) => lines.push({ label: k, text: String(v), isDefault: false }));
    return lines;
  }
  function optionLinesHtml(pipeline, options) {
    const lines = optionLines(pipeline, options);
    if (!lines.length) return '<div class="opt-line"><span class="k">옵션 없음</span><span class="v"></span></div>';
    return lines.map(l => `<div class="opt-line"><span class="k">${esc(l.label)}</span><span class="v">${esc(l.text)}${l.isDefault ? ' <span class="hint">(기본)</span>' : ""}</span></div>`).join("");
  }
  function optionSummary(pipeline, options) {
    return optionLines(pipeline, options).map(l => `${l.label}=${l.text}`).join(" · ") || "옵션 없음";
  }
  // 슬롯 키 → 파이프라인 id (옛 결과는 키가 곧 파이프라인)
  const slotOf = (r, key) => (r.slots || []).find(x => x.key === key);
  const pipelineOf = (r, key) => { const sl = slotOf(r, key); return sl ? sl.pipeline : key; };
  const slotTitle = (r, key) => { const sl = slotOf(r, key); return sl ? optionSummary(sl.pipeline, sl.options) : ""; };

  function renderStatus(r) {
    showErr("runErr", "");
    $("runId").textContent = (r.label ? `${r.label} · ` : "") + r.runId
      + (r.split ? ` · 청킹 ${r.split.minChars ?? "-"}/${r.split.maxChars ?? "-"}/${r.split.forceMergeChars ?? "-"}` : " · 청킹 기본")
      + ` · 청크 ${r.chunkCount}`;
    $("statusChips").innerHTML = `<span class="chip ${esc(r.status)}">${esc(r.status)}</span> ` +
      Object.entries(r.pipelines || {}).map(([id, p]) =>
        `<span class="chip ${esc(p.status)}" title="${esc(slotTitle(r, id))}">${dot(pipelineOf(r, id))}${esc(id)} ${esc(p.status)}${p.durationMs ? " · " + (p.durationMs / 1000).toFixed(1) + "s" : ""}</span>`).join(" ") +
      (r.persistError ? ` <span class="err">파일 저장 실패: ${esc(r.persistError)}</span>` : "");
  }

  /* ---------- 비교 ---------- */
  function renderCompare(r) {
    $("compare").hidden = false;
    const ids = Object.keys(r.pipelines || {});
    const ok = ids.filter(id => r.pipelines[id].status === "SUCCEEDED");
    const groupsOf = id => r.pipelines[id].groups || [];
    const quizzesOfId = id => r.pipelines[id].quizzes || [];
    const c = id => r.costs && r.costs[id];

    // 지표 (슬롯 열 안에 세로 표)
    const m = r.metrics || {};
    const rows = [
      ["문항 수", id => m[id] ? m[id].quizCount : "–"],
      ["위치 십분위", id => m[id] && m[id].positionDeciles ? spark(m[id].positionDeciles) : '<span class="muted">출처 없음</span>'],
      ["중복 쌍 / 률", id => m[id] ? `${m[id].duplicatePairs} / ${(m[id].duplicateRate * 100).toFixed(0)}%` : "–"],
      ["토큰(추정)", id => m[id] ? Number(m[id].estimatedTokens).toLocaleString() : "–"],
      ["지연", id => r.pipelines[id].durationMs ? (r.pipelines[id].durationMs / 1000).toFixed(1) + "s" : "–"],
      ["그룹 수", id => groupsOf(id).length || "–"],
      ["LLM 호출", id => callSummary(r.pipelines[id].steps)],
      ["실사용 토큰 (LangSmith)", id => c(id) ? `${Number(c(id).promptTokens).toLocaleString()} / ${Number(c(id).completionTokens).toLocaleString()} · ${c(id).llmCalls}건` : '<span class="muted">미조회</span>'],
      ["비용 $ (LangSmith)", id => c(id) ? `${Number(c(id).costUsd).toFixed(4)}${(c(id).unpricedModels || []).length ? ` <span class="err" title="가격표 미등록: ${esc(c(id).unpricedModels.join(", "))}">⚠ 일부 미산정</span>` : ""}` : '<span class="muted">미조회</span>'],
      ["문항당 $", id => c(id) && c(id).costPerQuizUsd != null ? Number(c(id).costPerQuizUsd).toFixed(4) : "–"],
      ["채점", id => { const g = gradeSummary(r, id); return g.graded ? `PASS ${g.pass} · FAIL ${g.fail} · 미채점 ${g.total - g.graded} · <b>FAIL율 ${(g.fail / g.graded * 100).toFixed(0)}%</b>` : `<span class="muted">미채점 (${g.total}문항)</span>`; }],
    ];
    const metricsOf = id => `<table class="metrics">${rows.map(([name, f]) => `<tr><th>${name}</th><td>${f(id)}</td></tr>`).join("")}</table>`;

    // 타임라인 — 청크 축 위 그룹 경계 (cluster는 청크마다 소속 클러스터 번호)
    const n = r.chunkCount || 0;
    const trackOf = id => {
      const groups = groupsOf(id);
      if (!groups.some(g => g.chunks)) {
        return groups.map(g => `<span style="flex:${g.chunkEnd - g.chunkStart};background:${colorOf(pipelineOf(r, id))};opacity:${g.quizCount ? 1 : .35}" title="${esc(`그룹 ${g.index} [${g.chunkStart},${g.chunkEnd}) 중요도 ${g.weight} · 배분 ${g.allocated} · 생성 ${g.quizCount}${g.reason ? "\n" + g.reason : ""}`)}">${g.quizCount}</span>`).join("");
      }
      // 이웃 클러스터 구분은 번호 홀짝으로 명암을 바꾼다
      return Array.from({ length: n }, (_, ch) => {
        const g = groups.find(x => x.chunks && x.chunks.includes(ch));
        if (!g) return '<span style="flex:1"></span>';
        const opacity = g.quizCount ? (g.index % 2 ? 1 : .7) : .25;
        return `<span style="flex:1;background:${colorOf(pipelineOf(r, id))};opacity:${opacity}" title="${esc(`클러스터 ${g.index} · 청크 ${g.chunks.join(",")} · 생성 ${g.quizCount}`)}">${g.index}</span>`;
      }).join("");
    };
    $("timeline").innerHTML = `<div class="muted">청크</div><div class="axis">${Array.from({ length: n }, (_, i) => `<span>${i}</span>`).join("")}</div>` +
      ok.map(id => `<div>${dot(pipelineOf(r, id))}${esc(id)}</div><div class="track">${trackOf(id)}</div>`).join("");

    // 배분 근거 — 세그먼트별 중요도·배분·생성 (근거가 있는 파이프라인만)
    const allocationOf = id => groupsOf(id).some(g => g.reason)
      ? `<details><summary class="muted">배분 근거</summary><table class="alloc"><tr><th>#</th><th>청크</th><th>w</th><th>배분</th><th>생성</th><th>근거</th></tr>` +
        groupsOf(id).map(g => `<tr><td>${g.index}</td><td>${g.chunkStart}–${g.chunkEnd - 1}</td><td>${g.weight}</td><td>${g.allocated}</td><td>${g.quizCount}</td><td class="muted">${esc(g.reason || "")}</td></tr>`).join("") + "</table></details>"
      : "";

    // 문항 + 채점 버튼 (PASS/FAIL 토글, 같은 버튼 재클릭은 해제)
    const quizzesOf = id => `<details open><summary><b>${quizzesOfId(id).length}문항</b></summary>` +
      quizzesOfId(id).map((q, i) => {
        const v = verdictOf(r, id, i);
        return `<div class="quiz${v === "FAIL" ? " graded-fail" : ""}"><div class="question">${esc(q.question)}${q.provenance ? `<span class="badge">청크 ${q.provenance.chunkStart}–${q.provenance.chunkEnd - 1}</span>` : '<span class="badge">출처 없음</span>'}` +
          `<span class="grade"><button class="pass${v === "PASS" ? " on" : ""}" data-grade="${esc(id)}" data-idx="${i}" data-verdict="PASS">PASS</button><button class="fail${v === "FAIL" ? " on" : ""}" data-grade="${esc(id)}" data-idx="${i}" data-verdict="FAIL">FAIL</button></span></div>` +
          `<ol>${(q.choices || []).map(ch => `<li class="${ch === q.answer ? "ans" : ""}">${esc(ch)}</li>`).join("")}</ol></div>`;
      }).join("") + "</details>";

    // 메타 — semantic 거리·refine 경계·cluster k 결정·LLM 호출
    const metaOf = id => {
      const meta = r.pipelines[id].meta || {};
      let html = "";
      if (meta.distances) {
        const cuts = new Set(meta.finalCuts || []);
        const max = Math.max(...meta.distances, 1e-9);
        html += `<div class="muted">인접 거리 (1−cos) · median ${num(meta.median)} · MAD ${num(meta.mad)} · target/max/min ${meta.targetChars}/${meta.maxChars}/${meta.minChars}${meta.oversizedSegments && meta.oversizedSegments.length ? " · 과대 세그먼트 " + esc(meta.oversizedSegments.join(",")) : ""}</div>` +
          `<div class="bars">${meta.distances.map((d, i) => `<i class="${cuts.has(i) ? "cut" : ""}" style="height:${(d / max * 100).toFixed(0)}%" title="청크 ${i}|${i + 1}: ${num(d)}"></i>`).join("")}</div>`;
      }
      if (meta.budget !== undefined && !meta.concepts && !meta.boundaries && !meta.distances) {
        html += `<div class="muted">예산 ${esc(meta.budget)}문항 지시 적용</div>`;
      }
      if (meta.budgetSource === "request") {
        html += `<div class="muted">경계 α ${esc(meta.boundaryAlpha)} · 최소 세그먼트 청크 ${esc(meta.minSegmentChunks)}</div>`;
      }
      if (meta.kMethod) {
        html += `<div class="muted">학습 목표 (${meta.learningGoalSource === "summaries" ? "청크 그룹 요약" : "개념 추출"})</div><div>${esc(meta.learningGoal || "")}</div>` +
          `<div class="muted top-gap">k 결정 ${esc(meta.kMethod)} · k=${esc(meta.k)} (${esc(meta.kSource)})${meta.conceptCount !== undefined ? ` · 개념 ${esc(meta.conceptCount)}개` : ""} · 급증점 제안 k=${esc(meta.dendrogramK)}${meta.communities !== undefined ? ` · Leiden 커뮤니티 ${esc(meta.communities)}개(이웃 ${esc(meta.leidenNeighbors)}, 해상도 ${esc(meta.leidenResolution)})${meta.mergedToCap ? " → 상한까지 병합" : ""}` : ""} · 클러스터당 ${esc(meta.quizzesPerCluster)}문항 · 학습 목표 ${meta.injectLearningGoal ? "주입" : "미주입"}${meta.emptyClusters && meta.emptyClusters.length ? " · 빈 클러스터 " + esc(meta.emptyClusters.join(",")) : ""}</div>`;
        if (meta.mergeDistances && meta.mergeDistances.length) {
          const h = meta.mergeDistances, max = Math.max(...h, 1e-9), cut = h.length - meta.k;
          html += `<div class="muted top-gap">병합 거리 (응집형 순서) · ✂ = 현재 k 위치, 제안 k=${esc(meta.dendrogramK)}</div>` +
            `<div class="bars">${h.map((d, i) => `<i class="${i === cut ? "cut" : ""}" style="height:${(d / max * 100).toFixed(0)}%" title="병합 ${i + 1}: ${num(d)} → 남은 클러스터 ${h.length - i}"></i>`).join("")}</div>`;
        }
        if (meta.concepts) html += `<ol>${meta.concepts.map(x => `<li>${esc(x)}</li>`).join("")}</ol>`;
      }
      if (meta.boundaries) {
        html += `<div class="muted">경계 판정 (sim &lt; α×baseline)${meta.budgetSource ? " · 예산: " + esc(meta.budgetSource) : ""}</div><table><tr><th>청크</th><th>sim</th><th>baseline</th><th>threshold</th><th>경계</th></tr>` +
          meta.boundaries.map(b => `<tr><td>${b.chunkIndex}</td><td>${num(b.similarity)}</td><td>${b.baselineMean == null ? "–" : num(b.baselineMean)}</td><td>${b.threshold == null ? "–" : num(b.threshold)}</td><td>${b.boundary ? "✂" : ""}</td></tr>`).join("") + "</table>";
      }
      const steps = r.pipelines[id].steps || [];
      if (steps.length) {
        html += `<details><summary class="muted">LLM 호출 ${steps.length}건</summary><table><tr><th>kind</th><th>seg</th><th>model</th><th>in</th><th>out</th><th>ms</th></tr>` +
          steps.map(s => `<tr><td>${esc(s.kind)}</td><td>${s.segment == null ? "–" : s.segment}</td><td>${esc(s.modelId || "–")}</td><td>${s.inputTokens}</td><td>${s.outputTokens}</td><td>${s.durationMs}</td></tr>`).join("") + "</table></details>";
      }
      return `<details><summary class="muted">메타</summary>${html || '<span class="muted">메타 없음</span>'}</details>`;
    };

    // 슬롯별 열 — 헤더(옵션 전부 한 줄씩) · 지표 · 문항(채점) · 배분 근거 · 메타
    $("slotResults").className = "results n" + Math.min(4, Math.max(1, ids.length));
    $("slotResults").innerHTML = ids.map(id => {
      const p = r.pipelines[id];
      const slot = slotOf(r, id);
      const head = `<div class="head">${dot(pipelineOf(r, id))}${esc(id)} <span class="chip ${esc(p.status)}">${esc(p.status)}</span></div><div class="opt-lines">${optionLinesHtml(pipelineOf(r, id), slot ? slot.options : {})}</div>`;
      if (p.status !== "SUCCEEDED") return `<div class="col">${head}<div class="err">${esc(p.error || "")}</div></div>`;
      return `<div class="col">${head}${metricsOf(id)}${quizzesOf(id)}${allocationOf(id)}${metaOf(id)}</div>`;
    }).join("") || '<span class="muted">결과 없음</span>';
    section.querySelectorAll("#wb-slotResults [data-grade]").forEach(b => b.onclick = () => toggleGrade(b.dataset.grade, +b.dataset.idx, b.dataset.verdict));

    $("raw").textContent = JSON.stringify(r, null, 2);
  }

  /* ---------- 채점 (PUT …/runs/{runId}/grades — 400ms 디바운스 저장) ---------- */
  function verdictOf(r, id, i) { return r.grades && r.grades[id] ? r.grades[id][String(i)] : undefined; }
  function gradeSummary(r, id) {
    const total = (r.pipelines[id].quizzes || []).length;
    const v = Object.values((r.grades && r.grades[id]) || {});
    const pass = v.filter(x => x === "PASS").length, fail = v.filter(x => x === "FAIL").length;
    return { total, pass, fail, graded: pass + fail };
  }
  let gradeTimer = null;
  function toggleGrade(id, i, verdict) {
    if (!run) return;
    const grades = JSON.parse(JSON.stringify(run.grades || {}));
    grades[id] = grades[id] || {};
    if (grades[id][String(i)] === verdict) delete grades[id][String(i)]; else grades[id][String(i)] = verdict;
    run.grades = grades;
    renderCompare(run);
    clearTimeout(gradeTimer);
    gradeTimer = setTimeout(async () => {
      try {
        const saved = await api("PUT", "/api/dev/workbench/runs/" + encodeURIComponent(run.runId) + "/grades", grades, { quiet: true });
        if (run && run.runId === saved.runId) run.grades = saved.grades;
      } catch (e) { showErr("runErr", "채점 저장 실패: " + e.message); }
    }, 400);
  }

  function callSummary(steps) {
    const cnt = {}; (steps || []).forEach(s => { cnt[s.kind] = (cnt[s.kind] || 0) + 1; });
    return Object.entries(cnt).map(([k, v]) => `${esc(k)}×${v}`).join(" ") || "–";
  }
  function spark(deciles) {
    const max = Math.max(...deciles, 1);
    return `<span class="spark" title="${deciles.join(", ")}">${deciles.map(v => `<i style="height:${Math.max(2, v / max * 22)}px" title="${v}"></i>`).join("")}</span>`;
  }

  /* ---------- 비용 · 원본 JSON ---------- */
  $("btnCosts").onclick = async () => {
    if (!run) return;
    $("btnCosts").disabled = true; $("costsNote").textContent = "조회 중…";
    try {
      run = await api("POST", "/api/dev/workbench/runs/" + encodeURIComponent(run.runId) + "/costs");
      renderCompare(run);
      const n = Object.values(run.costs || {}).reduce((a, x) => a + (x.llmCalls || 0), 0);
      $("costsNote").textContent = n ? `LLM 호출 ${n}건 반영` : "아직 트레이스가 없습니다 — 몇 초 뒤 다시 눌러주세요";
    } catch (e) { $("costsNote").textContent = e.message; }
    $("btnCosts").disabled = false;
  };
  $("btnDownload").onclick = () => {
    if (!run) return;
    const blob = new Blob([JSON.stringify(run, null, 2)], { type: "application/json" });
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob); a.download = run.runId + ".json"; a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 1000);
  };
  $("btnToggleRaw").onclick = () => { $("raw").hidden = !$("raw").hidden; };

  /* ---------- 초기화 ---------- */
  renderLogin();
  mountLogin(); // 페이지 로드 때 미리 마운트 — 숨긴 탭에서도 구글 iframe이 미리 로드돼 탭을 열면 바로 완성된 버튼이 보인다(auth.js 참고)
  if (loggedIn()) loadFiles();
})();
