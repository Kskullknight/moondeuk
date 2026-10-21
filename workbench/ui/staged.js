/* 문득 개발자 콘솔 — 단계 파이프라인 탭 (/api/dev/staged).
 * 전사(창) → 문장 청킹 → 청크별 개념 추출 → 문항 생성 → LLM 필터 를 단계별로 돌리고 모든 중간 산출물을 본다.
 * 프롬프트 8종(단계 4개 × 시스템·사용자)·단계별 모델 4종·옵션을 편집해 보낸다(비운 항목은 서버 기본). 전사 캐시 없음 — 실행마다 전사 LLM 호출(실 과금).
 * 이 IIFE는 #tab-staged 안의 DOM만 만지고 로그인·토큰·파일 목록·로그는 이 클로저 안에 산다(다른 탭과 공유 0).
 * 파일 목록은 GET /api/dev/workbench/files?fileType=PDF|PPT|PPTX 를 형식별로 호출해 합친다(전사부터 시작하므로 md·txt 없음).
 * 모델 후보는 /api/dev/config(transcribeModels·generationModels), 기본값·프롬프트 원문·자리표시자는 GET /api/dev/staged/defaults.
 */
(function () {
  "use strict";
  const section = document.getElementById("tab-staged");
  const $ = id => section.querySelector("#sp-" + id);
  const api = window.createApiClient({ storageKey: "dev.staged.tokens", logEl: $("log") });
  const call = api.call;
  const loggedIn = () => !!api.getTokens()?.accessToken;

  const FILE_TYPES = ["PDF", "PPT", "PPTX"];
  const OPTS = ["pagesPerWindow", "overlapPages", "percentile", "maxChars", "minChars", "minFragmentChars", "window",
    "maxConceptsPerChunk", "quizzesPerConcept", "keepPerConcept"];
  const CHUNK_OPTS = ["percentile", "maxChars", "minChars", "minFragmentChars", "window"];   // 서버 StagedOptions.chunk 안에 중첩
  const MODELS = ["transcribe", "concept", "generate", "filter"];                              // select id sp-m-<key>
  const PROMPTS = ["transcribeSystem", "transcribeUser", "conceptSystem", "conceptUser", "generateSystem", "generateUser", "filterSystem", "filterUser"]; // textarea id sp-pr-<key>
  const PREF_OPTS = "dev.staged.opts";
  const PREF_PROMPTS = "dev.staged.prompts";
  const POLL_MS = 2000;

  let config = null;        // /api/dev/config (첫 표시 때 1회)
  let defaults = null;      // /api/dev/staged/defaults {prompts, placeholders, options, models}
  let last = null;          // 마지막 실행 응답 JSON
  let timer = null;         // 폴링 타이머
  let currentRunId = null;  // 폴링 중인 runId — 다른 실행을 열면 이전 폴링 응답은 버린다
  let running = false;      // 폴링 중(실행 버튼 잠금)
  let savedPrompts = readJson(PREF_PROMPTS);   // 편집본(키 → 원문). 기본값과 같아지면 지운다

  /* ---------- 공용 ---------- */
  function esc(s) { return String(s ?? "").replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]); }
  function readJson(key) { try { return JSON.parse(localStorage.getItem(key) || "{}") || {}; } catch (e) { return {}; } }
  function writeJson(key, obj) { try { localStorage.setItem(key, JSON.stringify(obj)); } catch (e) { /* 저장 불가 환경 — 메모리만 */ } }
  function setBadge(id, text, cls) { const b = $(id); b.textContent = text; b.className = "badge" + (cls ? " " + cls : ""); }
  function showErr(id, msg) { const el = $(id); el.textContent = msg || ""; el.hidden = !msg; }
  function optNum(id) { const v = $(id).value.trim(); return v === "" ? undefined : Number(v); }
  function errText(r) { return r.json?.message || r.json?.code || r.text || ("HTTP " + r.status); }
  function secs(ms) { return (ms / 1000).toFixed(1) + "s"; }
  function elapsed(run) {
    const start = Date.parse(run.createdAt), end = run.finishedAt ? Date.parse(run.finishedAt) : Date.now();
    return Number.isFinite(start) && Number.isFinite(end) ? secs(Math.max(0, end - start)) : "–";
  }
  $("btnClearLog").onclick = () => { $("log").innerHTML = '<p class="muted">아직 요청 없음</p>'; };

  /* ---------- 옵션·모델 기억 (dev.staged.opts) ---------- */
  (function restoreOpts() {
    const saved = readJson(PREF_OPTS);
    OPTS.forEach(k => { if (saved[k] != null) $(k).value = saved[k]; });
  })();
  function saveOpts() {
    const o = {};
    OPTS.forEach(k => { o[k] = $(k).value; });
    MODELS.forEach(k => { o["model." + k] = $("m-" + k).value; });
    writeJson(PREF_OPTS, o);
  }
  OPTS.forEach(k => { $(k).oninput = saveOpts; });
  MODELS.forEach(k => { $("m-" + k).onchange = saveOpts; });
  // select 는 후보를 채운 뒤에 복원 — 후보에 없는 저장값은 버린다(selectedIndex -1 로 빈 값이 저장되는 것 방지)
  function restoreModels() {
    const saved = readJson(PREF_OPTS);
    MODELS.forEach(k => {
      const v = saved["model." + k];
      const sel = $("m-" + k);
      if (v && Array.from(sel.options).some(o => o.value === v)) sel.value = v;
    });
  }

  /* ---------- 로그인 (탭 독립) ---------- */
  function decodeSub(t) { try { return JSON.parse(atob(t.split(".")[1].replace(/-/g, "+").replace(/_/g, "/"))).sub; } catch (e) { return "?"; } }
  function renderLogin() {
    const li = loggedIn();
    $("btnLogout").disabled = !li;
    $("btnFiles").disabled = !li;
    $("fileInput").disabled = !li;
    $("btnUpload").disabled = !(li && $("fileInput").files.length);
    $("btnDefaults").disabled = !li;
    $("btnLoadRun").disabled = !li;
    $("who").textContent = li ? "memberId " + decodeSub(api.getTokens().accessToken) : "";
    setBadge("sLogin", li ? "로그인됨" : "미완료", li ? "ok" : "");
    updateButtons();
  }
  async function loginWithGoogle(credential) {
    showErr("loginErr", "");
    let r = await call("POST", "/api/auth/google", { idToken: credential }, { auth: false });
    if (r.status === 428 && r.json?.currentVersion) {
      r = await call("POST", "/api/auth/google", { idToken: credential, agreedTermsVersion: r.json.currentVersion }, { auth: false });
    }
    if (r.status !== 200 || !r.json?.accessToken) { showErr("loginErr", "로그인 실패 " + r.status + " — 로그 참고"); setBadge("sLogin", "실패 " + r.status, "err"); return; }
    api.setTokens({ accessToken: r.json.accessToken, refreshToken: r.json.refreshToken });
    if (r.json.termsAgreed === false) {
      const st = await call("GET", "/api/members/me/terms");
      if (st.status === 200 && !st.json?.termsAgreed) await call("POST", "/api/members/me/terms/agree", { termsVersion: st.json.currentVersion });
    }
    renderLogin();
    afterLogin();
  }
  function afterLogin() { loadFiles(); loadDefaults(); }
  $("btnLogout").onclick = async () => {
    const t = api.getTokens();
    if (t?.refreshToken) await call("POST", "/api/auth/logout", { refreshToken: t.refreshToken });
    api.clear();
    renderLogin();
  };
  async function mountLogin() {
    if (!config) {
      const r = await call("GET", "/api/dev/config", undefined, { auth: false, quiet: true });
      if (r.status !== 200 || !r.json?.googleClientId) { $("gsi").textContent = "설정 조회 실패 " + r.status + " — 게이트(app.dev-api.enabled) 확인"; return; }
      config = r.json;
      // 모델 후보 — 전사는 transcribeModels, 개념·생성·필터는 generationModels. 첫 항목 "(기본: …)" 은 defaults 를 받으면 그 값으로 바꾼다
      const fill = (key, models, def) => {
        $("m-" + key).innerHTML = `<option value="">(기본: ${esc(def || "서버 설정")})</option>` + (models || []).map(m => `<option value="${esc(m)}">${esc(m)}</option>`).join("");
      };
      fill("transcribe", config.transcribeModels, config.defaultTranscribeModel);
      MODELS.slice(1).forEach(k => fill(k, config.generationModels, config.defaultGenerationModel));
      restoreModels();
      if (loggedIn()) afterLogin();
    }
    window.mountGoogleLogin({ clientId: config.googleClientId, container: $("gsi"), onIdToken: loginWithGoogle });
  }
  document.addEventListener("dev:tab-shown", e => { if (e.detail?.tab === "staged") mountLogin(); });
  renderLogin();

  /* ---------- 파일 목록 (PDF·PPT·PPTX 형식별 호출 후 합침) — selectId 는 방금 올린 파일을 목록에서 고르는 용도 ---------- */
  async function loadFiles(selectId) {
    setBadge("sFiles", "조회 중…", "wait");
    const lists = await Promise.all(FILE_TYPES.map(t => call("GET", "/api/dev/workbench/files?fileType=" + t)));
    if (lists.some(r => r.status !== 200 || !Array.isArray(r.json?.files))) { setBadge("sFiles", "실패 " + lists.find(r => r.status !== 200)?.status, "err"); return; }
    const files = lists.flatMap((r, i) => r.json.files.map(f => ({ ...f, type: FILE_TYPES[i] })))
      .sort((a, b) => (b.createdAt || "").localeCompare(a.createdAt || ""));
    const keep = typeof selectId === "string" ? selectId : $("file").value;
    $("file").innerHTML = files.length
      ? files.map(f => `<option value="${esc(f.fileId)}">[${f.type}] ${esc(f.name)} · ${(f.fileSize / 1024).toFixed(1)}KB · ${esc((f.createdAt || "").slice(0, 10))}</option>`).join("")
      : '<option value="">(pdf·ppt·pptx 파일 없음 — 아래 업로드 후 새로고침)</option>';
    if (keep && files.some(f => f.fileId === keep)) $("file").value = keep;
    const counts = FILE_TYPES.map((t, i) => lists[i].json.files.length ? `${t} ${lists[i].json.files.length}` : "").filter(Boolean);
    setBadge("sFiles", counts.join(" · ") || "0개", "ok");
    updateButtons();
  }
  $("btnFiles").onclick = () => loadFiles();
  $("file").onchange = updateButtons;

  /* ---------- 파일 업로드 — presign → S3 직접 PUT → complete (서버 워크플로우 탭 소스 준비와 같은 흐름). 브라우저가 MIME 을
     비워 보내면 확장자로 보정한다(e2e.js MIME_BY_EXT 와 같은 값). 실행 목록은 pdf·ppt·pptx 만 받으므로 입력도 그 셋으로 제한 ---------- */
  const MIME_BY_EXT = { pdf: "application/pdf", ppt: "application/vnd.ms-powerpoint",
    pptx: "application/vnd.openxmlformats-officedocument.presentationml.presentation" };
  $("fileInput").onchange = () => { $("btnUpload").disabled = !(loggedIn() && $("fileInput").files.length); };
  $("btnUpload").onclick = async () => {
    const file = $("fileInput").files[0];
    if (!file) return;
    showErr("uploadErr", "");
    const ext = file.name.split(".").pop().toLowerCase();
    if (!MIME_BY_EXT[ext]) { showErr("uploadErr", "pdf·ppt·pptx 만 올릴 수 있습니다: " + file.name); return; }
    const contentType = file.type || MIME_BY_EXT[ext];
    $("btnUpload").disabled = true;
    try {
      setBadge("sUpload", "presign 요청 중…", "wait");
      const p = await call("POST", "/api/content/files/presign", { fileName: file.name, contentType, fileSize: file.size });
      if (p.status !== 201 || !p.json?.uploadUrl) throw new Error("presign 실패 " + p.status + " — " + errText(p));
      setBadge("sUpload", "S3 업로드 중…", "wait");
      let put;
      try { put = await fetch(p.json.uploadUrl, { method: "PUT", headers: { "Content-Type": contentType }, body: file }); }
      catch (e) { throw new Error("S3 PUT 실패 — 버킷 CORS 에 " + location.origin + " PUT 허용 여부 확인 (" + e + ")"); }
      if (!put.ok) throw new Error("S3 PUT 실패 " + put.status);
      setBadge("sUpload", "complete 요청 중…", "wait");
      const c = await call("POST", "/api/content/files/" + encodeURIComponent(p.json.contentId) + "/complete", { fileName: file.name });
      if (c.status !== 201 || !c.json?.fileId) throw new Error("complete 실패 " + c.status + " — " + errText(c));
      setBadge("sUpload", "업로드 완료 · " + file.name, "ok");
      $("fileInput").value = "";
      await loadFiles(c.json.fileId);
      if ($("file").value !== c.json.fileId) showErr("uploadErr", "올라갔지만 실행 목록에 없습니다 (fileType " + c.json.fileType + ")");
    } catch (e) { setBadge("sUpload", "실패", "err"); showErr("uploadErr", e.message); }
    finally { $("btnUpload").disabled = !(loggedIn() && $("fileInput").files.length); }
  };
  function updateButtons() { $("btnRun").disabled = running || !(loggedIn() && $("file").value); }

  /* ---------- 프롬프트 (defaults 원문 + 편집본 기억 dev.staged.prompts) ---------- */
  // 로그인 전에도 편집본은 보여 준다(기본값은 모른 채) — defaults 가 오면 저장본 없는 칸만 기본값으로 채운다
  PROMPTS.forEach(k => { if (savedPrompts[k] != null) $("pr-" + k).value = savedPrompts[k]; });

  const optionDefault = (o, k) => (CHUNK_OPTS.includes(k) ? (o.chunk ? o.chunk[k] : o[k]) : o[k]);

  async function loadDefaults() {
    setBadge("sPrompts", "불러오는 중…", "wait");
    const r = await call("GET", "/api/dev/staged/defaults");
    if (r.status !== 200 || !r.json?.prompts) { setBadge("sPrompts", "실패 " + r.status, "err"); return; }
    defaults = r.json;
    // 모델 "(기본: …)" 표기는 서버가 실제로 쓰는 기본값으로
    MODELS.forEach(k => { const first = $("m-" + k).options[0]; const d = defaults.models?.[k]; if (first && d) first.textContent = `(기본: ${d})`; });
    // 옵션 placeholder 는 서버 기본값
    const o = defaults.options || {};
    OPTS.forEach(k => { const d = optionDefault(o, k); if (d != null) $(k).placeholder = String(d); });
    if (optionDefault(o, "keepPerConcept") == null) $("keepPerConcept").placeholder = "전부";
    PROMPTS.forEach(k => {
      fillPrompt(k);
      const list = defaults.placeholders?.[k] || [];
      $("pr-" + k + "-ph").textContent = list.length ? "자리표시자 " + list.map(p => "{" + p + "}").join(" ") : "자리표시자 없음";
      $("pr-" + k + "-reset").disabled = false;
    });
    $("btnResetAll").disabled = false;
    renderPromptBadge();
  }
  $("btnDefaults").onclick = loadDefaults;

  const isEdited = k => defaults && $("pr-" + k).value !== defaults.prompts[k];
  const editedCount = () => PROMPTS.filter(isEdited).length;
  function renderPromptBadge() {
    const n = editedCount();
    setBadge("sPrompts", n ? `편집 ${n}개 (나머지 서버 기본)` : "서버 기본값", n ? "wait" : "ok");
  }
  function fillPrompt(k) {
    $("pr-" + k).value = savedPrompts[k] != null ? savedPrompts[k] : defaults.prompts[k];
    markPrompt(k);
  }
  function markPrompt(k) {
    const edited = isEdited(k);
    $("pr-" + k + "-box").classList.toggle("edited", !!edited);
    setBadge("pr-" + k + "-state", !defaults ? (savedPrompts[k] != null ? "편집본(기본값 미확인)" : "대기") : edited ? "편집됨" : "기본값", edited ? "wait" : defaults ? "ok" : "");
  }
  function onPromptInput(k) {
    const v = $("pr-" + k).value;
    if (defaults && v === defaults.prompts[k]) delete savedPrompts[k]; else savedPrompts[k] = v;
    writeJson(PREF_PROMPTS, savedPrompts);
    markPrompt(k);
    if (defaults) renderPromptBadge();
  }
  function resetPrompt(k) {
    if (!defaults) return;
    $("pr-" + k).value = defaults.prompts[k];
    delete savedPrompts[k];
    writeJson(PREF_PROMPTS, savedPrompts);
    markPrompt(k);
    renderPromptBadge();
  }
  PROMPTS.forEach(k => {
    $("pr-" + k).oninput = () => onPromptInput(k);
    $("pr-" + k + "-reset").onclick = () => resetPrompt(k);
    markPrompt(k);
  });
  $("btnResetAll").onclick = () => PROMPTS.forEach(resetPrompt);

  /* ---------- 실행 ---------- */
  $("btnRun").onclick = async () => {
    const fileId = $("file").value;
    if (!fileId) return;
    showErr("runErr", "");
    const body = { fileId };
    const label = $("label").value.trim();
    if (label) body.label = label;
    const options = {};
    OPTS.forEach(k => { const v = optNum(k); if (v !== undefined) options[k] = v; });
    if (Object.keys(options).length) body.options = options;
    const models = {};
    MODELS.forEach(k => { const v = $("m-" + k).value; if (v) models[k] = v; });
    if (Object.keys(models).length) body.models = models;
    // 프롬프트는 기본값과 다른 것만(비운 칸은 서버 기본) — 로그가 8종 원문으로 넘치지 않게
    const prompts = {};
    PROMPTS.forEach(k => { const v = $("pr-" + k).value; if (v.trim() && (!defaults || v !== defaults.prompts[k])) prompts[k] = v; });
    if (Object.keys(prompts).length) body.prompts = prompts;

    running = true; updateButtons();
    setBadge("sRun", "시작 요청 중…", "wait");
    const r = await call("POST", "/api/dev/staged/runs", body);
    if (r.status !== 202 || !r.json?.runId) {
      running = false; updateButtons();
      setBadge("sRun", "실패 " + r.status, "err");
      showErr("runErr", errText(r));
      return;
    }
    openRun(r.json.runId);
  };

  // 지난 실행 열기 — 재기동 후에도 저장된 JSON 을 서버가 읽어 준다. 폴링과 같은 경로
  $("btnLoadRun").onclick = () => {
    const runId = $("loadRunId").value.trim().replace(/\.json$/, "");
    if (!runId) return showErr("runErr", "runId 를 입력하세요");
    showErr("runErr", "");
    running = true; updateButtons();
    openRun(runId);
  };
  $("loadRunId").onkeydown = e => { if (e.key === "Enter") $("btnLoadRun").click(); };

  function openRun(runId) {
    clearTimeout(timer);
    currentRunId = runId;
    $("status").hidden = false;
    $("runId").textContent = runId;
    $("progress").textContent = "";
    $("result").hidden = true;
    poll(runId);
  }

  /* ---------- 폴링 (RUNNING 동안 2초) ---------- */
  // 폴링 응답은 로그에 쌓지 않고(2초마다 한 줄씩 늘어남) 끝난 시점의 마지막 응답만 로그에 남긴다.
  async function poll(runId) {
    clearTimeout(timer);
    const path = "/api/dev/staged/runs/" + encodeURIComponent(runId);
    const t0 = performance.now();
    const r = await call("GET", path, undefined, { quiet: true });
    if (runId !== currentRunId) return;   // 그 사이 다른 실행을 열었다
    const ms = Math.round(performance.now() - t0);
    if (r.status !== 200 || !r.json?.runId) {
      api.log({ method: "GET", path, status: r.status, ms, resText: r.text });
      running = false; updateButtons();
      setBadge("sRun", "조회 실패 " + r.status, "err");
      showErr("runErr", errText(r));
      return;
    }
    last = r.json;
    renderProgress(last);
    if (last.status === "RUNNING") { timer = setTimeout(() => poll(runId), POLL_MS); return; }
    api.log({ method: "GET", path, status: r.status, ms, resText: r.text });
    running = false; updateButtons();
    if (last.status === "FAILED") showErr("runErr", "실행 실패: " + (last.error || "(원인 없음)"));
    render(last);
  }

  // 배지 전이: 전사 중… → 청킹 중… → 청크 n/m → 통과 k / 생성 g · N.Ns | 실패: error
  function progress(run) {
    if (run.status === "RUNNING") {
      if (!run.transcription) return ["전사 중…", "wait"];
      if (!run.chunking) return ["청킹 중…", "wait"];
      const m = (run.chunks || []).length, n = (run.chunks || []).filter(c => c.status !== "RUNNING").length;
      return [`청크 ${n}/${m}`, "wait"];
    }
    if (run.status === "COMPLETED") { const s = run.summary || {}; return [`통과 ${s.kept ?? 0} / 생성 ${s.generated ?? 0} · ${elapsed(run)}`, "ok"]; }
    return [`실패: ${run.error || "(원인 없음)"}`, "err"];
  }
  function renderProgress(run) {
    const [text, cls] = progress(run);
    setBadge("sRun", text, cls);
    $("progress").textContent = summaryText(run) + " · " + elapsed(run);
  }

  /* ---------- 결과 렌더 ---------- */
  function summaryText(run) {
    const t = run.transcription, c = run.chunking, s = run.summary || {};
    const parts = [];
    if (t) parts.push(`창 ${t.windows.length}${t.windows.some(w => w.blank) ? ` (빈 창 ${t.windows.filter(w => w.blank).length})` : ""} · 전사 ${t.chars}자 · 전사 ${secs(t.durationMs)}`);
    else parts.push("전사 전");
    if (c) parts.push(`문장 ${c.sentenceCount} → 청크 ${c.chunks.length} (p${c.percentile} 임계 ${Number(c.threshold).toFixed(3)})`);
    const concepts = (run.chunks || []).reduce((n, ch) => n + (ch.concepts || []).length, 0);
    if ((run.chunks || []).length) parts.push(`개념 ${concepts} · 생성 ${s.generated ?? 0} · 통과 ${s.kept ?? 0} · 제거 ${s.removed ?? 0}${s.overflow ? ` (그중 유지 상한 초과 ${s.overflow})` : ""} · 정제 탈락 ${s.dropped ?? 0}` +
      ` · 청크 완료 ${s.completed ?? 0} / 실패 ${s.failed ?? 0} / 건너뜀 ${s.skipped ?? 0}`);
    return parts.join(" · ");
  }

  function render(run) {
    $("result").hidden = false;
    const m = run.settings?.models || {};
    $("summary").innerHTML =
      `<span class="badge ${esc(run.status)}">${esc(run.status)}</span> ${run.label ? `<b>${esc(run.label)}</b> · ` : ""}fileId <code>${esc(run.fileId)}</code>` +
      ` · 모델 전사 <code>${esc(m.transcribe)}</code> 개념 <code>${esc(m.concept)}</code> 생성 <code>${esc(m.generate)}</code> 필터 <code>${esc(m.filter)}</code><br>` +
      esc(summaryText(run)) + ` · 소요 ${esc(elapsed(run))}` +
      (run.persistError ? `<br><span class="err">저장 실패: ${esc(run.persistError)}</span>` : "");
    $("settings").innerHTML = settingsHtml(run.settings);
    $("quizzes").innerHTML = (run.quizzes || []).length
      ? run.quizzes.map(q => `<div class="q"><div class="qtype"><span class="badge">청크 ${q.chunkIndex}</span> <span class="badge concept">${q.conceptIndex != null ? `개념 [${q.conceptIndex}] ${esc(q.conceptName || "(이름 없음)")}` : "개념 미지정"}</span></div>${quizHtml(q)}</div>`).join("")
      : `<p class="muted">${run.status === "RUNNING" ? "진행 중" : "통과 문항 없음"}</p>`;
    $("transcription").querySelector(".body").innerHTML = transcriptionHtml(run.transcription);
    $("chunking").querySelector(".body").innerHTML = chunkingHtml(run.chunking);
    $("chunks").querySelector(".body").innerHTML = (run.chunks || []).length ? run.chunks.map(c => chunkCard(c, run)).join("") : '<p class="muted">청크 없음</p>';
    $("raw").textContent = JSON.stringify(run, null, 2);
  }

  // 설정 echo — 결과만으로 재현할 수 있게 서버가 채운 옵션·모델·프롬프트. 기본값과 다른 프롬프트는 "편집됨"
  function settingsHtml(s) {
    if (!s) return "";
    const o = s.options || {};
    const optLine = OPTS.map(k => `${k}=${esc(optionDefault(o, k) ?? "(전부)")}`).join(" · ");
    const modelLine = MODELS.map(k => `${k}=${esc(s.models?.[k])}`).join(" · ");
    const prompts = PROMPTS.map(k => {
      const edited = defaults && s.prompts?.[k] != null && s.prompts[k] !== defaults.prompts[k];
      return `<details class="sp-full"><summary>${k}${edited ? ' <span class="badge wait">편집됨</span>' : ""} · ${(s.prompts?.[k] || "").length}자</summary><pre>${esc(s.prompts?.[k])}</pre></details>`;
    }).join("");
    return `<details><summary>실행 설정 — 옵션·모델·프롬프트 (서버가 기본값을 채운 실제 적용값)</summary>` +
      `<p class="muted">옵션: ${optLine}</p><p class="muted">모델: ${modelLine}</p>${prompts}</details>`;
  }

  // 문항 1개 — 보기가 있으면 정답 강조, 없으면 정답 줄. 근거 원문이 있으면 쪽수와 함께 아래에
  function quizHtml(q) {
    const choices = (q.choices || []).length
      ? `<ol>${q.choices.map(c => `<li class="${c === q.answer ? "ans" : ""}">${esc(c)}</li>`).join("")}</ol>`
      : `<div class="ans">정답: ${esc(q.answer)}</div>`;
    return `<div class="question">${esc(q.question)}</div>${choices}${evidenceHtml(q)}`;
  }

  // 쪽수 [3,4,5,8] → "p.3–5, 8"
  function pagesText(pages) {
    const ps = (pages || []).slice().sort((a, b) => a - b);
    const parts = [];
    for (let i = 0; i < ps.length; i++) {
      let j = i;
      while (j + 1 < ps.length && ps[j + 1] === ps[j] + 1) j++;
      parts.push(i === j ? String(ps[i]) : `${ps[i]}–${ps[j]}`);
      i = j;
    }
    return parts.length ? "p." + parts.join(", ") : "";
  }

  // 근거 원문 — 서버가 청크 문장에서 찾은 쪽수(matched), 못 찾으면 청크 전체 쪽수와 "근거 불일치"
  function evidenceHtml(q) {
    if (!q.evidence) return "";
    const pages = pagesText(q.pages);
    const where = q.evidenceMatched
      ? (pages ? `<span class="badge">${esc(pages)}</span>` : "")
      : `<span class="badge wait">근거 불일치</span>${pages ? ` <span class="muted">청크 ${esc(pages)}</span>` : ""}`;
    return `<div class="sp-evidence">${where} <span class="muted">근거</span> ${esc(q.evidence).replace(/\n/g, "<br>")}</div>`;
  }

  function callsTable(calls) {
    if (!(calls || []).length) return '<p class="muted">호출 기록 없음</p>';
    return `<div class="table-wrap"><table><thead><tr><th>kind</th><th>#</th><th>model</th><th>입력 토큰(추정)</th><th>출력 토큰(추정)</th><th>ms</th></tr></thead><tbody>` +
      calls.map(c => `<tr><td>${esc(c.kind)}</td><td>${c.segment ?? ""}</td><td><code>${esc(c.modelId || "")}</code></td><td>${c.inputTokens ?? ""}</td><td>${c.outputTokens ?? ""}</td><td>${c.durationMs ?? ""}</td></tr>`).join("") +
      `</tbody></table></div>`;
  }

  // ① 전사 — 창 표(페이지 범위·글자 수·빈 창·소요) + 호출 기록 + 전사본 전문
  function transcriptionHtml(t) {
    if (!t) return '<p class="muted">전사 전</p>';
    const rows = t.windows.map((w, i) => `<tr${w.blank ? ' class="muted"' : ""}><td>${i + 1}</td><td>${w.pageStart}–${w.pageEnd}</td><td>${w.chars}</td><td>${[w.blank ? "빈 창(제외)" : "", w.perPage ? `쪽 누락(응답 ${w.returnedPages}쪽) → 쪽별 재전사` : ""].filter(Boolean).join(" · ")}</td><td>${w.durationMs}</td></tr>`).join("");
    return `<p class="muted">창 ${t.windows.length} · 전사본 ${t.chars}자 · ${secs(t.durationMs)}</p>` +
      `<div class="table-wrap"><table><thead><tr><th>#</th><th>페이지</th><th>글자</th><th>비고</th><th>ms</th></tr></thead><tbody>${rows}</tbody></table></div>` +
      `<details class="sp-full"><summary>호출 기록 ${(t.calls || []).length}건</summary>${callsTable(t.calls)}</details>` +
      `<details class="sp-full"><summary>전사본 전문 (${t.chars}자)</summary><pre>${esc(t.text)}</pre></details>`;
  }

  // ② 문장 청킹 — 청크 목록(번호·글자 수·문장 범위), 전문은 details
  function chunkingHtml(c) {
    if (!c) return '<p class="muted">청킹 전</p>';
    return `<p class="muted">문장 ${c.sentenceCount} · 청크 ${c.chunks.length} · 임계 p${c.percentile} = ${Number(c.threshold).toFixed(3)} · 컷 ${(c.finalCuts || []).length}</p>` +
      c.chunks.map(ch => `<details class="sp-full"><summary>청크 ${ch.index} · ${ch.chars}자 · 문장 ${ch.sentenceStart + 1}–${ch.sentenceEnd}</summary><pre>${esc(ch.text)}</pre></details>`).join("");
  }

  // ③ 청크 카드 — 상태·실패 단계·오류·학습 목표·개념·생성 문항(판정)·호출 기록
  function chunkCard(c, run) {
    const text = (run.chunking?.chunks || []).find(x => x.index === c.index);
    const verdictOf = n => (c.verdicts || []).find(v => v.quiz === n);
    const quizzes = (c.generated || []).map((q, i) => {
      const v = verdictOf(i + 1);
      const drop = !!v && v.keep === false;
      // score 는 필터 모델 점수(0~100, 없으면 생략), overflow 는 필터는 통과했지만 개념당 유지 상한에 밀린 문항
      const score = v && v.score != null ? ` <span class="badge">점수 ${esc(v.score)}</span>` : "";
      const verdict = !v ? '<div class="sp-verdict muted">판정 없음</div>'
        : v.keep ? `<div class="sp-verdict keep">✓ 통과${score}${v.reason ? " — " + esc(v.reason) : ""}</div>`
          : v.overflow ? `<div class="sp-verdict drop">△ 유지 상한 초과(필터는 통과)${score}${v.reason ? " — " + esc(v.reason) : ""}</div>`
            : `<div class="sp-verdict drop">✗ 제거${score}${v.reason ? " — " + esc(v.reason) : ""}</div>`;
      const concept = q.conceptIndex != null ? `<span class="badge concept">개념 [${q.conceptIndex}]</span>` : '<span class="badge">개념 미지정</span>';
      return `<div class="sp-quiz${drop ? " sp-drop" : ""}"><div class="muted">[${i + 1}] ${concept}${q.negative ? ' <span class="badge">부정형</span>' : ""}</div>${quizHtml(q)}${verdict}</div>`;
    }).join("");
    const concepts = (c.concepts || []).length
      ? `<ol class="sp-concepts">${c.concepts.map(k => `<li><b>[${k.index}] ${esc(k.name)}</b>${k.definition ? ` — ${esc(k.definition)}` : ""}</li>`).join("")}</ol>`
      : '<p class="muted">개념 없음</p>';
    return `<div class="sp-chunk ${esc(c.status)}">` +
      `<div class="head"><b>청크 ${c.index}</b> <span class="badge ${esc(c.status)}">${esc(c.status)}</span>` +
      `${c.stage ? ` <span class="badge err">실패 단계 ${esc(c.stage)}</span>` : ""}` +
      `${text ? ` <span class="muted">${text.chars}자 · 문장 ${text.sentenceStart + 1}–${text.sentenceEnd}</span>` : ""}` +
      ` <span class="muted">개념 ${(c.concepts || []).length} · 생성 ${(c.generated || []).length} · 정제 탈락 ${c.dropped ?? 0} · 판정 ${(c.verdicts || []).length} · ${secs(c.durationMs || 0)}</span></div>` +
      `${c.error ? `<p class="err">${esc(c.error)}</p>` : ""}` +
      `${c.status === "SKIPPED" ? '<p class="muted">개념 0개 → 생성·필터 건너뜀</p>' : ""}` +
      `${c.learningGoal ? `<p><span class="muted">학습 목표</span> ${esc(c.learningGoal)}</p>` : ""}` +
      `<div class="muted">개념</div>${concepts}` +
      `<div class="muted">생성 문항 ${(c.generated || []).length}${(c.generated || []).length ? " — 번호는 필터 판정의 quiz 번호" : ""}</div>${quizzes || '<p class="muted">생성 문항 없음</p>'}` +
      `<details class="sp-full"><summary>호출 기록 ${(c.calls || []).length}건</summary>${callsTable(c.calls)}</details>` +
      `${text ? `<details class="sp-full"><summary>청크 원문 (${text.chars}자)</summary><pre>${esc(text.text)}</pre></details>` : ""}` +
      `</div>`;
  }

  $("btnRaw").onclick = () => { $("raw").hidden = !$("raw").hidden; };
  $("btnDownload").onclick = () => {
    if (!last) return;
    const blob = new Blob([JSON.stringify(last, null, 2)], { type: "application/json" });
    const a = document.createElement("a"); a.href = URL.createObjectURL(blob); a.download = `staged-${last.runId}.json`; a.click(); URL.revokeObjectURL(a.href);
  };
})();
