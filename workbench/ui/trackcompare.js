/* 문득 개발자 콘솔 — 트랙 비교 탭 (/api/dev/track-compare, DEV-630).
 * 파일 하나를 운영 단계 기본값으로 전사·문장 청킹하고, 청크마다 트랙 라우터 off(현행 프롬프트)·on(트랙 프롬프트) 결과를 나란히 본다.
 * 한 행 = 청크 하나: 원문 | 분류 트랙·사유 | off 개념·유지 문항 | on 개념·유지 문항. 상단 요약 바와 트랙 칩으로 걸러 본다.
 * 전사·청킹은 서버가 파일·설정별로 캐시한다(두 번째 실행부터 "캐시" 배지). 청크당 개념·생성·필터 LLM 호출이 단계 실행의 약 2배(실 과금).
 * 이 IIFE는 #tab-track 안의 DOM만 만지고 로그인·토큰·파일 목록·로그는 이 클로저 안에 산다(다른 탭과 공유 0).
 */
(function () {
  "use strict";
  const section = document.getElementById("tab-track");
  const $ = id => section.querySelector("#tc-" + id);
  const api = window.createApiClient({ storageKey: "dev.track.tokens", logEl: $("log") });
  const call = api.call;
  const loggedIn = () => !!api.getTokens()?.accessToken;

  const FILE_TYPES = ["PDF", "PPT", "PPTX", "DOC", "DOCX", "MD", "TXT"];
  const TRACKS = ["FACT", "PROCESS", "RULE", "QUANTITATIVE", "SCENARIO", "VOCAB"];
  const TRACK_LABEL = { FACT: "팩트·매핑", PROCESS: "절차·메커니즘", RULE: "규정·기준", QUANTITATIVE: "계산·수식", SCENARIO: "시나리오", VOCAB: "단어장" };
  const POLL_MS = 2000;

  let config = null;
  let last = null;          // 마지막 실행 응답
  let timer = null;
  let currentRunId = null;
  let trackFilter = null;   // 선택한 트랙(없으면 전체)

  /* ---------- 공용 ---------- */
  function esc(s) { return String(s ?? "").replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]); }
  function setBadge(id, text, cls) { const b = $(id); b.textContent = text; b.className = "badge" + (cls ? " " + cls : ""); }
  function showErr(id, msg) { const el = $(id); el.textContent = msg || ""; el.hidden = !msg; }
  function errText(r) { return r.json?.message || r.json?.code || r.text || ("HTTP " + r.status); }
  function trackChip(type, extra) {
    if (!type) return '<span class="badge">분류 없음</span>';
    return `<span class="tc-track t-${esc(type)}${extra ? " " + extra : ""}">${esc(TRACK_LABEL[type] || type)}</span>`;
  }
  $("btnClearLog").onclick = () => { $("log").innerHTML = '<p class="muted">아직 요청 없음</p>'; };

  /* ---------- 로그인 (탭 독립) ---------- */
  function decodeSub(t) { try { return JSON.parse(atob(t.split(".")[1].replace(/-/g, "+").replace(/_/g, "/"))).sub; } catch (e) { return "?"; } }
  function renderLogin() {
    const li = loggedIn();
    $("btnLogout").disabled = !li;
    $("btnFiles").disabled = !li;
    $("btnHistory").disabled = !li;
    $("btnRun").disabled = !li;
    $("who").textContent = li ? "memberId " + decodeSub(api.getTokens().accessToken) : "";
    setBadge("sLogin", li ? "로그인됨" : "미완료", li ? "ok" : "");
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
  function afterLogin() { loadFiles(); loadHistory(); }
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
  document.addEventListener("dev:tab-shown", e => { if (e.detail?.tab === "track") mountLogin(); });
  renderLogin();

  /* ---------- 파일 목록 (형식별 호출 후 합침) ---------- */
  async function loadFiles() {
    setBadge("sFiles", "조회 중…", "wait");
    const lists = await Promise.all(FILE_TYPES.map(t => call("GET", "/api/dev/workbench/files?fileType=" + t, undefined, { quiet: true })));
    if (lists.some(r => r.status !== 200 || !Array.isArray(r.json?.files))) { setBadge("sFiles", "실패 " + lists.find(r => r.status !== 200)?.status, "err"); return; }
    const files = lists.flatMap((r, i) => r.json.files.map(f => ({ ...f, type: FILE_TYPES[i] })))
      .sort((a, b) => (b.createdAt || "").localeCompare(a.createdAt || ""));
    const keep = $("file").value;
    $("file").innerHTML = files.length
      ? files.map(f => `<option value="${esc(f.fileId)}">[${f.type}] ${esc(f.name)} · ${(f.fileSize / 1024).toFixed(1)}KB · ${esc((f.createdAt || "").slice(0, 10))}</option>`).join("")
      : '<option value="">(파일 없음 — 서버 워크플로우 탭이나 앱에서 업로드 후 새로고침)</option>';
    if (keep && files.some(f => f.fileId === keep)) $("file").value = keep;
    setBadge("sFiles", files.length + "개", "ok");
  }
  $("btnFiles").onclick = loadFiles;

  /* ---------- 실행 목록 ---------- */
  async function loadHistory() {
    const r = await call("GET", "/api/dev/track-compare/runs", undefined, { quiet: true });
    if (r.status !== 200 || !Array.isArray(r.json)) { $("history").innerHTML = `<p class="err">목록 실패 ${r.status}</p>`; return; }
    $("history").innerHTML = r.json.length ? `<table class="tc-hist"><thead><tr><th>파일</th><th>메모</th><th>시작</th><th>상태</th><th>청크</th><th></th></tr></thead><tbody>`
      + r.json.map(run => `<tr data-run="${esc(run.runId)}"${run.runId === currentRunId ? ' class="sel"' : ""}>
          <td>${esc(run.fileName)}</td><td>${esc(run.label || "")}</td><td>${esc((run.createdAt || "").replace("T", " ").slice(0, 19))}</td>
          <td><span class="badge ${esc(run.status)}">${esc(run.status)}</span>${run.cacheHit ? ' <span class="badge">캐시</span>' : ""}</td>
          <td>${run.chunkCount}</td><td><button class="small">열기</button></td></tr>`).join("") + "</tbody></table>"
      : '<p class="muted">아직 실행 없음</p>';
    $("history").querySelectorAll("tr[data-run]").forEach(tr => { tr.querySelector("button").onclick = () => openRun(tr.dataset.run); });
  }
  $("btnHistory").onclick = loadHistory;

  /* ---------- 실행·폴링 ---------- */
  $("btnRun").onclick = async () => {
    showErr("runErr", "");
    const fileId = $("file").value;
    if (!fileId) { showErr("runErr", "파일을 고르세요"); return; }
    const r = await call("POST", "/api/dev/track-compare/runs", { fileId, label: $("label").value.trim() || null, noCache: $("noCache").checked });
    if (r.status !== 202) { showErr("runErr", "시작 실패 " + r.status + " — " + errText(r)); return; }
    openRun(r.json.runId);
    loadHistory();
  };
  function openRun(runId) {
    currentRunId = runId;
    trackFilter = null;
    clearTimeout(timer);
    poll(runId);
  }
  async function poll(runId) {
    const r = await call("GET", "/api/dev/track-compare/runs/" + encodeURIComponent(runId), undefined, { quiet: true });
    if (runId !== currentRunId) return;
    if (r.status !== 200) { showErr("runErr", "조회 실패 " + r.status + " — " + errText(r)); setBadge("sRun", "실패", "err"); return; }
    last = r.json;
    render();
    if (last.status === "RUNNING") { setBadge("sRun", `진행 중 ${last.chunks.length}/${last.chunkCount || "?"}`, "wait"); timer = setTimeout(() => poll(runId), POLL_MS); }
    else { setBadge("sRun", last.status, last.status === "COMPLETED" ? "ok" : "err"); loadHistory(); }
  }

  /* ---------- 렌더 ---------- */
  // 서버 ChunkOutcome.kept() 와 같은 규칙 — 판정이 없는 문항도 유지(VOCAB 템플릿 문항은 필터를 거치지 않아 판정이 없다, DEV-658)
  function keptOf(outcome) {
    if (!outcome || outcome.status !== "COMPLETED") return [];
    const verdicts = outcome.verdicts || [];
    return (outcome.generated || []).filter((q, i) => {
      const v = verdicts.find(x => x.quiz === i + 1);
      return !v || v.keep;
    });
  }
  function droppedOf(outcome) {
    if (!outcome) return [];
    return (outcome.verdicts || []).filter(v => !v.keep).map(v => ({ quiz: outcome.generated[v.quiz - 1], verdict: v })).filter(d => d.quiz);
  }
  function quizHtml(q, verdict) {
    const pages = q.pages?.length ? ` <span class="muted">p.${q.pages.join(",")}</span>` : "";
    const why = verdict ? `<div class="tc-why">${verdict.overflow ? "초과" : "탈락"} — ${esc(verdict.reason)}</div>` : "";
    return `<li class="${verdict ? "dropped" : ""}"><div class="q">${esc(q.question)}${pages}</div>
      <div class="a">정답 <b>${esc(q.answer)}</b> · ${q.choices.filter(c => c !== q.answer).map(esc).join(" / ")}</div>${why}</li>`;
  }
  function sideHtml(outcome) {
    if (!outcome) return '<p class="muted">대기 중…</p>';
    if (outcome.status === "FAILED") return `<p class="err">실패 (${esc(outcome.stage)}) — ${esc(outcome.error)}</p>`;
    if (outcome.status === "SKIPPED") return '<p class="muted">개념 0개 — 건너뜀</p>';
    const concepts = (outcome.concepts || []).map(c => {
      const parts = String(c.definition || "").split(" | ");
      return `<li><b>${esc(c.name)}</b> ${esc(parts[0])}${parts.slice(1).map(p => `<div class="sec">${esc(p)}</div>`).join("")}</li>`;
    }).join("");
    const kept = keptOf(outcome);
    const dropped = $("showDropped").checked ? droppedOf(outcome) : [];
    const conceptLabel = outcome.vocab?.length
      ? `파싱 단어 ${outcome.vocab.length} 중 선택 ${outcome.concepts.length}` : `개념 ${outcome.concepts.length}`;
    return `<div class="tc-label">${conceptLabel}</div><ol class="tc-concepts">${concepts}</ol>
      <div class="tc-label">유지 문항 ${kept.length}${outcome.verdicts?.length ? ` / 생성 ${outcome.generated.length}` : ""}</div>
      <ol class="tc-quizzes">${kept.map(q => quizHtml(q)).join("")}${dropped.map(d => quizHtml(d.quiz, d.verdict)).join("")}</ol>`;
  }
  function render() {
    const run = last;
    $("result").hidden = false;
    $("meta").innerHTML = `<b>${esc(run.fileName)}</b>${run.label ? " · " + esc(run.label) : ""} · <span class="badge ${esc(run.status)}">${esc(run.status)}</span>`
      + (run.cacheHit ? ' <span class="badge ok">전사·청킹 캐시</span>' : ' <span class="badge">새로 전사·청킹</span>')
      + ` · 청크 ${run.chunks.length}/${run.chunkCount || "?"}` + (run.error ? ` <span class="err">${esc(run.error)}</span>` : "");
    const s = run.summary || { trackCounts: {}, fallbackCount: 0, offQuizzes: 0, onQuizzes: 0 };
    $("summary").innerHTML = TRACKS.filter(t => s.trackCounts?.[t]).map(t =>
      `<button class="tc-filter${trackFilter === t ? " on" : ""}" data-track="${t}">${trackChip(t)} ${s.trackCounts[t]}</button>`).join("")
      + (trackFilter ? ' <button class="small" data-track="">전체 보기</button>' : "")
      + ` <span class="muted">· 폴백 ${s.fallbackCount} · 유지 문항 off <b>${s.offQuizzes}</b> → on <b>${s.onQuizzes}</b></span>`;
    $("summary").querySelectorAll("[data-track]").forEach(b => { b.onclick = () => { trackFilter = b.dataset.track || null; render(); }; });

    const rows = run.chunks.filter(p => !trackFilter || p.on?.knowledgeType === trackFilter);
    $("rows").innerHTML = rows.length ? rows.map(p => {
      const fallback = (p.on?.routeReason || "").startsWith("분류 실패");
      const pages = p.pages?.length ? `p.${p.pages[0]}${p.pages.length > 1 ? "–" + p.pages[p.pages.length - 1] : ""}` : "";
      return `<div class="tc-row">
        <div class="tc-cell"><div class="tc-label">청크 ${p.index} <span class="muted">${pages} · ${p.text.length}자</span></div>
          <details><summary>${esc(p.text.slice(0, 120))}${p.text.length > 120 ? "…" : ""}</summary><pre class="tc-text">${esc(p.text)}</pre></details></div>
        <div class="tc-cell">${trackChip(p.on?.knowledgeType, fallback ? "fallback" : "")}${fallback ? ' <span class="badge err">폴백</span>' : ""}
          <div class="tc-reason">${esc(p.on?.routeReason || "")}</div></div>
        <div class="tc-cell">${sideHtml(p.off)}</div>
        <div class="tc-cell">${sideHtml(p.on)}</div>
      </div>`;
    }).join("") : '<p class="muted">표시할 청크 없음</p>';
  }
  $("showDropped").onchange = () => { if (last) render(); };
})();
