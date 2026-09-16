/* 문득 개발자 콘솔 — 워크벤치 탭 (구 /workbench/index.html 이식 — 청킹 파이프라인 비교, DEV-442).
 * 이 IIFE는 #tab-workbench 안의 DOM만 만지고, 로그인·토큰·설정·실행 결과·폴링 타이머·로그는 전부 이 클로저 안에 산다(다른 탭과 공유 0).
 *
 * 경로: GET /api/dev/config · GET /api/dev/workbench/files?fileType=MD · POST /api/dev/workbench/runs
 *       · GET /api/dev/workbench/runs/{runId}(RUNNING 동안 2초 폴링) · POST /api/dev/workbench/runs/{runId}/costs
 * api(): createApiClient.call(절대 throw 안 함) 위에 구 페이지 의미를 얹는다 —
 *        non-2xx는 throw, 401은 자동 로그아웃, 403 TERMS_NOT_AGREED는 약관 동의 후 1회 재시도.
 * localStorage: dev.workbench.tokens({accessToken, refreshToken}) · dev.workbench.model · dev.workbench.genModel
 */
(function () {
  "use strict";
  const section = document.getElementById("tab-workbench");
  const $ = id => section.querySelector("#wb-" + id);
  const client = window.createApiClient({ storageKey: "dev.workbench.tokens", logEl: $("log") });
  const loggedIn = () => !!client.getTokens()?.accessToken;
  const PREF = { model: "dev.workbench.model", genModel: "dev.workbench.genModel" };

  let config = null;   // /api/dev/config 응답 (첫 표시 때 1회)
  let run = null;      // 마지막 실행 결과 (폴링·costs로 갱신)
  let timer = null;    // 폴링 타이머

  const COLORS = { baseline: "var(--p-baseline)", refine: "var(--p-refine)", semantic: "var(--p-semantic)" };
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

  // 설정은 첫 표시 때 1회(파이프라인 체크박스·모델 드롭다운을 채움) — 이 탭이 보일 때마다 GIS 버튼을 자기 컨테이너에 재마운트한다(auth.js 주석 참고).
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

  /* ---------- 폼 ---------- */
  function renderPipelines(ids) {
    $("pipelines").innerHTML = ids.map(id =>
      `<label><input type="checkbox" value="${esc(id)}" checked>${dot(id)}${esc(id)}</label>`).join("")
      || '<span class="muted">(설정 pipelines 비어 있음)</span>';
  }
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

  $("btnRun").onclick = async () => {
    showErr("formErr", "");
    const pipelines = [...$("pipelines").querySelectorAll("input:checked")].map(i => i.value);
    const fileId = $("file").value;
    const summaryModelId = $("model").value;
    const generationModelId = $("genModel").value;
    if (!fileId) return showErr("formErr", "파일을 선택하세요");
    if (!pipelines.length) return showErr("formErr", "파이프라인을 하나 이상 선택하세요");
    if (!summaryModelId) return showErr("formErr", "요약 모델을 선택하세요");
    setPref(PREF.model, summaryModelId);
    setPref(PREF.genModel, generationModelId);
    const options = {};
    const sem = {};
    if ($("sTarget").value) sem.targetChars = +$("sTarget").value;
    if ($("sMax").value) sem.maxChars = +$("sMax").value;
    if ($("sMin").value) sem.minChars = +$("sMin").value;
    if (Object.keys(sem).length) options.semantic = sem;
    const body = { fileId, pipelines, summaryModelId, generationModelId, options };
    if ($("budget").value) body.totalBudget = +$("budget").value;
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
  function renderStatus(r) {
    showErr("runErr", "");
    $("statusChips").innerHTML = `<span class="chip ${esc(r.status)}">${esc(r.status)}</span> ` +
      Object.entries(r.pipelines || {}).map(([id, p]) =>
        `<span class="chip ${esc(p.status)}">${dot(id)}${esc(id)} ${esc(p.status)}${p.durationMs ? " · " + (p.durationMs / 1000).toFixed(1) + "s" : ""}</span>`).join(" ") +
      (r.persistError ? ` <span class="err">파일 저장 실패: ${esc(r.persistError)}</span>` : "");
  }

  /* ---------- 비교 ---------- */
  function renderCompare(r) {
    $("compare").hidden = false;
    const ids = Object.keys(r.pipelines || {});
    const ok = ids.filter(id => r.pipelines[id].status === "SUCCEEDED");
    const groupsOf = id => r.pipelines[id].groups || [];
    const c = id => r.costs && r.costs[id];

    // 지표
    const m = r.metrics || {};
    const rows = [
      ["상태", id => `<span class="chip ${esc(r.pipelines[id].status)}">${esc(r.pipelines[id].status)}</span>${r.pipelines[id].error ? `<div class="err">${esc(r.pipelines[id].error)}</div>` : ""}`],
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
    ];
    $("metrics").innerHTML = `<tr><th></th>${ids.map(id => `<th>${dot(id)}${esc(id)}</th>`).join("")}</tr>` +
      rows.map(([name, f]) => `<tr><th>${name}</th>${ids.map(id => `<td>${f(id)}</td>`).join("")}</tr>`).join("");

    // 타임라인 — 청크 축 위 그룹 경계
    const n = r.chunkCount || 0;
    $("timeline").innerHTML = `<div class="muted">청크</div><div class="axis">${Array.from({ length: n }, (_, i) => `<span>${i}</span>`).join("")}</div>` +
      ok.map(id => `<div>${dot(id)}${esc(id)}</div><div class="track">` +
        groupsOf(id).map(g => `<span style="flex:${g.chunkEnd - g.chunkStart};background:${colorOf(id)};opacity:${g.quizCount ? 1 : .35}" title="${esc(`그룹 ${g.index} [${g.chunkStart},${g.chunkEnd}) 중요도 ${g.weight} · 배분 ${g.allocated} · 생성 ${g.quizCount}${g.reason ? "\n" + g.reason : ""}`)}">${g.quizCount}</span>`).join("") + "</div>").join("");

    // 배분 근거 — 세그먼트별 중요도·배분·생성
    $("allocation").innerHTML = ok.filter(id => groupsOf(id).some(g => g.reason)).map(id =>
      `<div><div>${dot(id)}<b>${esc(id)}</b></div><table class="alloc"><tr><th>#</th><th>청크</th><th>w</th><th>배분</th><th>생성</th><th>근거</th></tr>` +
      groupsOf(id).map(g => `<tr><td>${g.index}</td><td>${g.chunkStart}–${g.chunkEnd - 1}</td><td>${g.weight}</td><td>${g.allocated}</td><td>${g.quizCount}</td><td class="muted">${esc(g.reason || "")}</td></tr>`).join("") + "</table></div>").join("")
      || '<span class="muted">배분 근거 없음</span>';

    // 문항
    $("quizzes").innerHTML = ok.map(id => `<details open><summary>${dot(id)}${esc(id)} · ${(r.pipelines[id].quizzes || []).length}문항</summary>` +
      (r.pipelines[id].quizzes || []).map(q => `<div class="quiz"><div class="question">${esc(q.question)}${q.provenance ? `<span class="badge">청크 ${q.provenance.chunkStart}–${q.provenance.chunkEnd - 1}</span>` : '<span class="badge">출처 없음</span>'}</div><ol>${(q.choices || []).map(ch => `<li class="${ch === q.answer ? "ans" : ""}">${esc(ch)}</li>`).join("")}</ol></div>`).join("") + "</details>").join("")
      || '<span class="muted">성공한 파이프라인 없음</span>';

    // 메타 — semantic 거리·경계 판정·LLM 호출
    $("meta").innerHTML = ok.map(id => {
      const meta = r.pipelines[id].meta || {};
      let html = "";
      if (meta.distances) {
        const cuts = new Set(meta.finalCuts || []);
        const max = Math.max(...meta.distances, 1e-9);
        html += `<div class="muted">인접 거리 (1−cos) · median ${num(meta.median)} · MAD ${num(meta.mad)} · target/max/min ${meta.targetChars}/${meta.maxChars}/${meta.minChars}${meta.oversizedSegments && meta.oversizedSegments.length ? " · 과대 세그먼트 " + esc(meta.oversizedSegments.join(",")) : ""}</div>` +
          `<div class="bars">${meta.distances.map((d, i) => `<i class="${cuts.has(i) ? "cut" : ""}" style="height:${(d / max * 100).toFixed(0)}%" title="청크 ${i}|${i + 1}: ${num(d)}"></i>`).join("")}</div>`;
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
      return `<div><div>${dot(id)}<b>${esc(id)}</b></div>${html || '<span class="muted">메타 없음</span>'}</div>`;
    }).join("") || '<span class="muted">메타 없음</span>';

    $("raw").textContent = JSON.stringify(r, null, 2);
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
