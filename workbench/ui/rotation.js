/* 문득 개발자 콘솔 — 회전 판정 탭 (/api/dev/rotation).
 * PDF 쪽을 렌더해 시계 0·90·180·270 으로 돌린 시험을 만들고 OpenAI Decisions API 로 방향을 판정한 결과만 본다(전사·생성 없음).
 * 이 IIFE는 #tab-rotation 안의 DOM만 만지고 로그인·토큰·파일 목록·로그는 이 클로저 안에 산다(다른 탭과 공유 0).
 * 파일 목록은 GET /api/dev/workbench/files?fileType=PDF|PPT|PPTX 를 형식별로 호출해 합친다.
 * 기본값(옵션·문구·모델·쪽 상한)은 GET /api/dev/rotation/defaults.
 */
(function () {
  "use strict";
  const section = document.getElementById("tab-rotation");
  const $ = id => section.querySelector("#rt-" + id);
  const api = window.createApiClient({ storageKey: "dev.rotation.tokens", logEl: $("log") });
  const call = api.call;
  const loggedIn = () => !!api.getTokens()?.accessToken;

  const FILE_TYPES = ["PDF", "PPT", "PPTX"];
  const NUM_OPTS = ["pageFrom", "pageTo", "longEdgePx", "threshold"];
  const SEL_OPTS = ["baseRotation", "detail"];
  const PROMPTS = ["absolutePrompt", "absoluteInstructions", "comparePrompt", "compareInstructions"]; // textarea id rt-pr-<key>
  const LABELS = ["A", "B", "C", "D"];
  const METHOD_NAME = { ABSOLUTE: "절대 판정", COMPARE: "4방향 비교" };
  const PREF_OPTS = "dev.rotation.opts";
  const PREF_PROMPTS = "dev.rotation.prompts";
  const POLL_MS = 2000;

  let config = null;        // /api/dev/config (첫 표시 때 1회)
  let defaults = null;      // /api/dev/rotation/defaults {options, prompts, model, maxPages}
  let last = null;          // 마지막 실행 응답 JSON
  let timer = null;
  let currentRunId = null;
  let running = false;
  const blobs = new Map();  // 바이너리 경로 → object URL (실행을 새로 열면 해제)

  /* ---------- 공용 ---------- */
  function esc(s) { return String(s ?? "").replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]); }
  function readJson(key) { try { return JSON.parse(localStorage.getItem(key) || "{}") || {}; } catch (e) { return {}; } }
  function writeJson(key, obj) { try { localStorage.setItem(key, JSON.stringify(obj)); } catch (e) { /* 저장 불가 환경 — 메모리만 */ } }
  function setBadge(id, text, cls) { const b = $(id); b.textContent = text; b.className = "badge" + (cls ? " " + cls : ""); }
  function showErr(id, msg) { const el = $(id); el.textContent = msg || ""; el.hidden = !msg; }
  function errText(r) { return r.json?.message || r.json?.code || r.text || ("HTTP " + r.status); }
  function pct(v) { return v == null ? "–" : (v * 100).toFixed(1) + "%"; }
  function num(v, d = 0) { return v == null ? "–" : Number(v).toFixed(d); }
  function secs(ms) { return (ms / 1000).toFixed(1) + "s"; }
  function elapsed(run) {
    const start = Date.parse(run.createdAt), end = run.finishedAt ? Date.parse(run.finishedAt) : Date.now();
    return Number.isFinite(start) && Number.isFinite(end) ? secs(Math.max(0, end - start)) : "–";
  }
  $("btnClearLog").onclick = () => { $("log").innerHTML = '<p class="muted">아직 요청 없음</p>'; };

  /* ---------- 옵션 기억 (dev.rotation.opts) ---------- */
  (function restoreOpts() {
    const saved = readJson(PREF_OPTS);
    [...NUM_OPTS, ...SEL_OPTS, "model"].forEach(k => { if (saved[k] != null) $(k).value = saved[k]; });
    if (saved.mAbsolute != null) $("mAbsolute").checked = saved.mAbsolute;
    if (saved.mCompare != null) $("mCompare").checked = saved.mCompare;
  })();
  function saveOpts() {
    const o = {};
    [...NUM_OPTS, ...SEL_OPTS, "model"].forEach(k => { o[k] = $(k).value; });
    o.mAbsolute = $("mAbsolute").checked;
    o.mCompare = $("mCompare").checked;
    writeJson(PREF_OPTS, o);
    updateEstimate();
  }
  [...NUM_OPTS, "model"].forEach(k => { $(k).oninput = saveOpts; });
  [...SEL_OPTS, "mAbsolute", "mCompare"].forEach(k => { $(k).onchange = saveOpts; });

  function methods() { return [$("mAbsolute").checked && "ABSOLUTE", $("mCompare").checked && "COMPARE"].filter(Boolean); }
  function updateEstimate() {
    const from = Number($("pageFrom").value || defaults?.options.pageFrom || 1);
    const to = Number($("pageTo").value || defaults?.options.pageTo || 10);
    const pages = Math.max(0, to - from + 1);
    const m = methods().length;
    const images = pages * 4 * (($("mAbsolute").checked ? 1 : 0) + ($("mCompare").checked ? 4 : 0));
    $("estimate").textContent = (m ? `정답률 측정: 호출 최대 ${pages * 4 * m}회 · 이미지 ${images}장` : "정답률 측정: 방식을 하나 이상 고르세요") +
      ` · 자동 보정: 호출 최대 ${pages}회 · 이미지 ${pages * 4}장 (문서가 더 짧으면 그만큼 줄어듦)`;
    updateButtons();
  }

  /* ---------- 로그인 (탭 독립) ---------- */
  function decodeSub(t) { try { return JSON.parse(atob(t.split(".")[1].replace(/-/g, "+").replace(/_/g, "/"))).sub; } catch (e) { return "?"; } }
  function renderLogin() {
    const li = loggedIn();
    $("btnLogout").disabled = !li;
    $("btnFiles").disabled = !li;
    $("btnLoadRun").disabled = !li;
    $("btnResetPrompts").disabled = !li;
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
      if (loggedIn()) afterLogin();
    }
    window.mountGoogleLogin({ clientId: config.googleClientId, container: $("gsi"), onIdToken: loginWithGoogle });
  }
  document.addEventListener("dev:tab-shown", e => { if (e.detail?.tab === "rotation") mountLogin(); });
  renderLogin();

  /* ---------- 파일 목록 ---------- */
  async function loadFiles() {
    setBadge("sFiles", "조회 중…", "wait");
    const lists = await Promise.all(FILE_TYPES.map(t => call("GET", "/api/dev/workbench/files?fileType=" + t)));
    if (lists.some(r => r.status !== 200 || !Array.isArray(r.json?.files))) { setBadge("sFiles", "실패 " + lists.find(r => r.status !== 200)?.status, "err"); return; }
    const files = lists.flatMap((r, i) => r.json.files.map(f => ({ ...f, type: FILE_TYPES[i] })))
      .sort((a, b) => (b.createdAt || "").localeCompare(a.createdAt || ""));
    const keep = $("file").value;
    $("file").innerHTML = files.length
      ? files.map(f => `<option value="${esc(f.fileId)}">[${f.type}] ${esc(f.name)} · ${(f.fileSize / 1024).toFixed(1)}KB · ${esc((f.createdAt || "").slice(0, 10))}</option>`).join("")
      : '<option value="">(pdf·ppt·pptx 파일 없음 — 서버 워크플로우 탭 4단계나 앱에서 업로드 후 새로고침)</option>';
    if (keep && files.some(f => f.fileId === keep)) $("file").value = keep;
    setBadge("sFiles", files.length + "개", "ok");
    updateButtons();
  }
  $("btnFiles").onclick = loadFiles;
  $("file").onchange = updateButtons;
  function updateButtons() {
    const ready = !running && loggedIn() && !!$("file").value;
    $("btnRun").disabled = !(ready && methods().length);
    $("btnCorrect").disabled = !ready;
  }

  /* ---------- 기본값·문구 (편집본 기억 dev.rotation.prompts) ---------- */
  async function loadDefaults() {
    setBadge("sPrompts", "불러오는 중…", "wait");
    const r = await call("GET", "/api/dev/rotation/defaults");
    if (r.status !== 200 || !r.json?.prompts) { setBadge("sPrompts", "실패 " + r.status, "err"); return; }
    defaults = r.json;
    const o = defaults.options;
    $("pageFrom").placeholder = o.pageFrom;
    $("pageTo").placeholder = o.pageTo;
    $("longEdgePx").placeholder = o.longEdgePx;
    $("threshold").placeholder = o.threshold;
    $("model").placeholder = defaults.model;
    const saved = readJson(PREF_PROMPTS);
    PROMPTS.forEach(k => { $("pr-" + k).value = saved[k] ?? defaults.prompts[k]; markPrompt(k); });
    renderPromptBadge();
    updateEstimate();
  }
  function markPrompt(k) {
    const edited = !!defaults && $("pr-" + k).value !== defaults.prompts[k];
    $("pr-" + k).closest(".rt-prompt").classList.toggle("edited", edited);
    return edited;
  }
  function renderPromptBadge() {
    const n = PROMPTS.filter(markPrompt).length;
    setBadge("sPrompts", n ? `편집 ${n}개` : "기본값", n ? "wait" : "ok");
  }
  PROMPTS.forEach(k => {
    $("pr-" + k).oninput = () => {
      const saved = readJson(PREF_PROMPTS);
      if (defaults && $("pr-" + k).value === defaults.prompts[k]) delete saved[k]; else saved[k] = $("pr-" + k).value;
      writeJson(PREF_PROMPTS, saved);
      renderPromptBadge();
    };
  });
  $("btnResetPrompts").onclick = () => {
    if (!defaults) return;
    writeJson(PREF_PROMPTS, {});
    PROMPTS.forEach(k => { $("pr-" + k).value = defaults.prompts[k]; });
    renderPromptBadge();
  };

  /* ---------- 실행 ---------- */
  $("btnRun").onclick = () => startRun("EVALUATE");
  $("btnCorrect").onclick = () => startRun("CORRECT");
  async function startRun(mode) {
    const fileId = $("file").value;
    if (!fileId) return;
    showErr("runErr", "");
    const body = { fileId };
    const label = $("label").value.trim();
    if (label) body.label = label;
    const model = $("model").value.trim();
    if (model) body.model = model;
    const options = mode === "CORRECT" ? { mode } : { mode, methods: methods() };
    NUM_OPTS.forEach(k => { const v = $(k).value.trim(); if (v !== "") options[k] = Number(v); });
    if (mode === "EVALUATE" && $("baseRotation").value !== "") options.baseRotation = Number($("baseRotation").value);
    if ($("detail").value) options.detail = $("detail").value;
    body.options = options;
    const prompts = {};
    PROMPTS.forEach(k => { const v = $("pr-" + k).value; if (v.trim() && (!defaults || v !== defaults.prompts[k])) prompts[k] = v; });
    if (Object.keys(prompts).length) body.prompts = prompts;

    running = true; updateButtons();
    setBadge("sRun", "시작 요청 중…", "wait");
    const r = await call("POST", "/api/dev/rotation/runs", body);
    if (r.status !== 202 || !r.json?.runId) {
      running = false; updateButtons();
      setBadge("sRun", "실패 " + r.status, "err");
      showErr("runErr", errText(r));
      return;
    }
    openRun(r.json.runId);
  }

  $("btnLoadRun").onclick = () => {
    const runId = $("loadRunId").value.trim().replace(/\.json$/, "").replace(/^rotation-/, "");
    if (!runId) return showErr("runErr", "runId 를 입력하세요");
    showErr("runErr", "");
    running = true; updateButtons();
    openRun(runId);
  };
  $("loadRunId").onkeydown = e => { if (e.key === "Enter") $("btnLoadRun").click(); };

  function openRun(runId) {
    clearTimeout(timer);
    blobs.forEach(url => URL.revokeObjectURL(url));
    blobs.clear();
    $("pdfs").hidden = true;
    $("pdfBefore").removeAttribute("src");
    $("pdfAfter").removeAttribute("src");
    currentRunId = runId;
    $("status").hidden = false;
    $("runId").textContent = runId;
    $("progress").textContent = "";
    $("result").hidden = true;
    poll(runId);
  }

  /* ---------- 폴링 (RUNNING 동안 2초, 끝난 응답만 로그에) ---------- */
  async function poll(runId) {
    clearTimeout(timer);
    const path = "/api/dev/rotation/runs/" + encodeURIComponent(runId);
    const t0 = performance.now();
    const r = await call("GET", path, undefined, { quiet: true });
    if (runId !== currentRunId) return;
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
    api.log({ method: "GET", path, status: r.status, ms, resText: r.text.length > 4000 ? r.text.slice(0, 4000) + "… (미리보기 생략)" : r.text });
    running = false; updateButtons();
    if (last.status === "FAILED") showErr("runErr", "실행 실패: " + (last.error || "(원인 없음)"));
    render(last);
  }

  function renderProgress(run) {
    if (run.status === "RUNNING") {
      setBadge("sRun", run.plannedTrials ? `판정 ${run.doneTrials}/${run.plannedTrials}` : "렌더 중…", "wait");
    } else if (run.status === "COMPLETED") {
      setBadge("sRun", `완료 ${run.doneTrials}건 · ${elapsed(run)}`, "ok");
    } else {
      setBadge("sRun", `실패: ${run.error || "(원인 없음)"}`, "err");
    }
    $("progress").textContent = `${run.pages?.length || 0}쪽 렌더 · 판정 ${run.doneTrials}/${run.plannedTrials || "?"} · ${elapsed(run)}`;
  }

  /* ---------- 결과 ---------- */
  function render(run) {
    $("result").hidden = false;
    const s = run.settings || {}, o = s.options || {};
    const tokens = (run.trials || []).reduce((n, t) => n + (t.inputTokens || 0), 0);
    $("summary").innerHTML =
      `<span class="badge ${esc(run.status)}">${esc(run.status)}</span> ${run.label ? `<b>${esc(run.label)}</b> · ` : ""}fileId <code>${esc(run.fileId)}</code>` +
      ` · 모델 <code>${esc(s.model)}</code> · 쪽 ${o.pageFrom}~${o.pageTo} (문서 ${run.pageCount ?? "?"}쪽) · 원본 보정각 ${o.baseRotation}° · 장변 ${o.longEdgePx}px · detail ${esc(o.detail)}` +
      `<br>시험 ${run.doneTrials}/${run.plannedTrials} · 입력 토큰 합계 ${tokens.toLocaleString()} · 소요 ${esc(elapsed(run))}` +
      (run.persistError ? `<br><span class="err">저장 실패: ${esc(run.persistError)}</span>` : "");
    const correcting = o.mode === "CORRECT";
    $("eval").hidden = correcting;
    $("correct").hidden = !correcting;
    if (correcting) {
      renderCorrection(run);
    } else {
      $("methods").innerHTML = (run.summary || []).map(methodHtml).join("");
      $("pages").innerHTML = pagesHtml(run);
    }
    $("raw").textContent = JSON.stringify(run, (k, v) => (k === "preview" ? "(생략)" : v), 2);
  }

  function methodHtml(m) {
    const rows = (list, label) => `<table class="rt-thr"><thead><tr><th>${label} ≥</th><th>자동 회전</th><th>커버리지</th><th>정답률</th></tr></thead><tbody>` +
      list.map(r => `<tr><td>${r.threshold}</td><td>${r.covered}</td><td>${pct(r.coverage)}</td><td><b>${pct(r.accuracy)}</b></td></tr>`).join("") + "</tbody></table>";
    const cols = Object.keys(Object.values(m.confusion || {})[0] || {});
    const confusion = `<table class="rt-conf"><thead><tr><th>정답 ＼ 선택</th>${cols.map(c => `<th>${esc(c)}</th>`).join("")}</tr></thead><tbody>` +
      Object.entries(m.confusion || {}).map(([exp, row]) => `<tr><th>${esc(exp)}</th>${cols.map(c => {
        const n = row[c] || 0;
        return `<td class="${n ? (c === exp ? "hit" : "miss") : ""}">${n}</td>`;
      }).join("")}</tr>`).join("") + "</tbody></table>";
    return `<div class="rt-method"><h3>${esc(METHOD_NAME[m.method] || m.method)} — 정답률 <b>${pct(m.accuracy)}</b> (${m.correct}/${m.answered})</h3>` +
      `<p class="muted">시험 ${m.total} · 응답 ${m.answered} · unreadable ${m.unreadable} · 거절 ${m.refused} · 오류 ${m.errors} · 평균 입력 ${num(m.avgInputTokens)}토큰 · 평균 ${m.avgDurationMs == null ? "–" : secs(m.avgDurationMs)}</p>` +
      `<div class="rt-grid3"><div><div class="muted">혼동표</div>${confusion}</div>` +
      `<div><div class="muted">고른 선택지 확률 문턱</div>${rows(m.byProbability || [], "확률")}</div>` +
      `<div><div class="muted">confidence 문턱</div>${rows(m.byConfidence || [], "conf")}</div></div></div>`;
  }

  // 시험 결과 색 — 정답 hit, 오답 miss, 선택 없음·unreadable 은 none
  function cls(t) { return t.error || !t.choice || t.choice === "unreadable" ? "none" : (t.correct ? "hit" : "miss"); }
  function caption(t) {
    if (t.error) return `<span class="err" title="${esc(t.error)}">오류</span>`;
    if (!t.choice) return `<span title="${esc(t.refusal)}">거절</span>`;
    const p = (t.probabilities || []).find(x => x.value === t.choice)?.probability;
    return `정답 ${esc(t.expected)} · <b>${esc(t.choice)}</b> ${p == null ? "" : p.toFixed(2)}` + (t.confidence == null ? "" : ` <span class="muted">c${t.confidence.toFixed(2)}</span>`);
  }
  function probsTitle(t) { return (t.probabilities || []).map(p => `${p.value}: ${p.probability.toFixed(2)}`).join("  "); }
  function thumb(src, deg, size, extra = "") {
    return `<span class="rt-thumb ${extra}" style="width:${size}px;height:${size}px"><img src="${src}" style="transform:rotate(${deg}deg)" alt=""></span>`;
  }

  function pagesHtml(run) {
    const methodsRun = run.settings?.options?.methods || [];
    const byPage = new Map();
    (run.trials || []).forEach(t => { if (!byPage.has(t.page)) byPage.set(t.page, []); byPage.get(t.page).push(t); });
    const head = `<tr><th>쪽</th><th>원본</th>${methodsRun.map(m => `<th>${esc(METHOD_NAME[m])}</th>`).join("")}</tr>`;
    const body = (run.pages || []).map(p => {
      const trials = byPage.get(p.page) || [];
      const cells = methodsRun.map(m => {
        const list = trials.filter(t => t.method === m);
        const items = list.map(t => {
          if (m === "ABSOLUTE") {
            return `<div class="rt-trial ${cls(t)}" title="${esc(probsTitle(t))}">${thumb(p.preview, t.appliedRotation, 72)}<div class="cap">돌림 ${t.appliedRotation}° → ${caption(t)}</div></div>`;
          }
          const grid = (t.cellRotations || []).map((deg, j) => {
            const mark = LABELS[j] === t.expected ? "ans" : (LABELS[j] === t.choice ? "pick" : "");
            return `<span class="rt-cell ${mark}">${thumb(p.preview, deg, 34)}<i>${LABELS[j]}</i></span>`;
          }).join("");
          return `<div class="rt-trial ${cls(t)}" title="${esc(probsTitle(t))}"><div class="rt-quad">${grid}</div><div class="cap">${caption(t)}</div></div>`;
        }).join("");
        const ok = list.filter(t => t.correct).length;
        return `<td><div class="muted">${ok}/${list.length} 정답</div><div class="rt-trials">${items || '<span class="muted">대기</span>'}</div></td>`;
      }).join("");
      return `<tr><td><b>${p.page}</b>${p.pdfRotate ? `<div class="muted">/Rotate ${p.pdfRotate}</div>` : ""}</td>` +
        `<td>${thumb(p.preview, 0, 96)}<div class="muted">${p.width}×${p.height}</div></td>${cells}</tr>`;
    }).join("");
    return `<table class="rt-pages"><thead>${head}</thead><tbody>${body || `<tr><td colspan="4" class="muted">렌더된 쪽 없음</td></tr>`}</tbody></table>`;
  }

  /* ---------- 자동 보정 — 쪽별 보정 전·후, PDF 두 칸 ---------- */
  // 바이너리(쪽 이미지·PDF)는 Bearer 가 필요해 img/iframe 에 경로를 바로 못 넣는다 — fetch 해 blob URL 로 그린다(다운로드 없음)
  async function blobUrl(path) {
    if (blobs.has(path)) return blobs.get(path);
    const res = await fetch(path, { headers: { Authorization: "Bearer " + (api.getTokens()?.accessToken || "") } });
    if (!res.ok) throw new Error(path + " → HTTP " + res.status);
    const url = URL.createObjectURL(await res.blob());
    blobs.set(path, url);
    return url;
  }
  function runPath(run, suffix) { return "/api/dev/rotation/runs/" + encodeURIComponent(run.runId) + suffix; }

  function correctionBadge(c) {
    if (c.error) return `<span class="badge err" title="${esc(c.error)}">오류</span>`;
    if (c.angle == null) return `<span class="badge">${c.refusal ? "거절" : "판단 불가(unreadable)"}</span>`;
    if (c.applied) return `<span class="badge ok">시계 ${c.angle}° 회전</span>`;
    if (c.angle === 0) return `<span class="badge">정방향 유지</span>`;
    return `<span class="badge wait">문턱 미달 — ${c.angle}° 후보, 그대로 둠</span>`;
  }

  function renderCorrection(run) {
    const cs = run.correctionSummary || {}, o = run.settings.options;
    $("correctSummary").innerHTML = `쪽 <b>${cs.pages ?? 0}</b> · 돌림 <b>${cs.rotated ?? 0}</b> · 정방향 유지 ${cs.upright ?? 0} · 문턱 미달 ${cs.belowThreshold ?? 0}` +
      ` · 판단 불가·오류 ${cs.undecided ?? 0} · 문턱 ${o.threshold} · 입력 토큰 ${(cs.inputTokens ?? 0).toLocaleString()}`;
    const only = $("onlyRotated").checked;
    const pages = new Map((run.pages || []).map(p => [p.page, p]));
    const rows = (run.corrections || []).filter(c => !only || c.applied).map(c => {
      const p = pages.get(c.page) || {};
      const prob = c.angle == null ? "" : ` · 확률 ${c.probability.toFixed(2)}` + (c.confidence == null ? "" : ` · conf ${c.confidence.toFixed(2)}`);
      const probs = (c.probabilities || []).map(x => `${x.value}: ${x.probability.toFixed(2)}`).join("  ");
      const img = deg => `<div class="rt-big"><img data-src="${esc(runPath(run, "/pages/" + c.page))}" style="transform:rotate(${deg}deg)" alt=""></div>`;
      return `<div class="rt-row ${c.applied ? "applied" : ""}"><div class="head"><b>${c.page}쪽</b> ${correctionBadge(c)}` +
        `<span class="muted" title="${esc(probs)}">선택 ${esc(c.choice ?? "–")}${prob}</span></div>` +
        `<div class="rt-pair"><div><div class="muted">보정 전 (/Rotate ${p.pdfRotate ?? 0})</div>${img(0)}</div>` +
        `<div><div class="muted">보정 후 (/Rotate ${c.pdfRotate})</div>${img(c.applied ? c.angle : 0)}</div></div></div>`;
    }).join("");
    $("compare").innerHTML = rows || `<p class="muted">${only ? "돌린 쪽 없음" : "판정한 쪽 없음"}</p>`;
    $("compare").querySelectorAll("img[data-src]").forEach(async el => {
      try { el.src = await blobUrl(el.dataset.src); } catch (e) { el.alt = e.message; }
    });
  }
  $("onlyRotated").onchange = () => { if (last?.settings?.options?.mode === "CORRECT") renderCorrection(last); };

  $("btnPdf").onclick = async () => {
    if (!last) return;
    const box = $("pdfs");
    box.hidden = !box.hidden;
    if (box.hidden || $("pdfAfter").getAttribute("src")) return;
    const btn = $("btnPdf"), label = btn.textContent;
    btn.disabled = true;
    btn.textContent = "PDF 불러오는 중… (원본은 S3 에서 받아 큰 파일은 수 초)";
    try {
      const [before, after] = await Promise.all([blobUrl(runPath(last, "/original")), blobUrl(runPath(last, "/corrected"))]);
      $("pdfBefore").src = before;
      $("pdfAfter").src = after;
    } catch (e) {
      showErr("runErr", "PDF 불러오기 실패: " + e.message);
    } finally {
      btn.disabled = false;
      btn.textContent = label;
    }
  };

  $("btnRaw").onclick = () => { $("raw").hidden = !$("raw").hidden; };
  $("btnDownload").onclick = () => {
    if (!last) return;
    const blob = new Blob([JSON.stringify(last, null, 2)], { type: "application/json" });
    const a = document.createElement("a"); a.href = URL.createObjectURL(blob); a.download = `rotation-${last.runId}.json`; a.click(); URL.revokeObjectURL(a.href);
  };
  updateEstimate();
})();
