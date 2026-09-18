/* 문득 개발자 콘솔 — 청킹 미리보기 탭 (구 E2E 하네스 카드 4.5·4.6·4.7·4.8 이식, /api/dev/previews/*).
 * 이 IIFE는 #tab-previews 안의 DOM만 만지고, 로그인·토큰·파일 목록·로그는 전부 이 클로저 안에 산다(다른 탭과 공유 0).
 * 파일 목록은 GET /api/dev/workbench/files?fileType= 로 받고, 요약 모델 후보는 GET /api/dev/config 의 summaryModels 를 쓴다.
 */
(function () {
  "use strict";
  const section = document.getElementById("tab-previews");
  const $ = id => section.querySelector("#pv-" + id);
  const api = window.createApiClient({ storageKey: "dev.previews.tokens", logEl: $("log") });
  const call = api.call;
  const loggedIn = () => !!api.getTokens()?.accessToken;

  let config = null;   // /api/dev/config 응답 (첫 표시 때 1회)
  let files = [];      // 마지막 새로고침 결과 [{fileId, name, fileSize, createdAt}] + 조회 형식
  let filesType = "";

  const CARDS = ["split", "stacked", "pdfSplit", "tokenCount"];

  /* ---------- 공용 ---------- */
  function esc(s) { return String(s ?? "").replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]); }
  function pretty(v) { try { return JSON.stringify(typeof v === "string" ? JSON.parse(v) : v, null, 2); } catch (e) { return String(v); } }
  function setBadge(id, text, cls) { const b = $(id); b.textContent = text; b.className = "badge" + (cls ? " " + cls : ""); }
  function preBlock(text) { return `<pre>${esc(pretty(text))}</pre>`; }
  function num(id) { const v = $(id).value.trim(); return v ? Number(v) : undefined; }
  $("btnClearLog").onclick = () => { $("log").innerHTML = '<p class="muted">아직 요청 없음</p>'; };

  /* ---------- 로그인 (탭 독립) ---------- */
  function decodeSub(t) { try { return JSON.parse(atob(t.split(".")[1].replace(/-/g, "+").replace(/_/g, "/"))).sub; } catch (e) { return "?"; } }
  function renderLogin() {
    const li = loggedIn();
    $("btnLogout").disabled = !li;
    $("btnFiles").disabled = !li;
    $("who").textContent = li ? "memberId " + decodeSub(api.getTokens().accessToken) : "";
    setBadge("sLogin", li ? "로그인됨" : "미완료", li ? "ok" : "");
    updateButtons();
  }
  function showLoginErr(msg) { const el = $("loginErr"); el.textContent = msg; el.hidden = !msg; }

  // 신규 가입은 428 → 서버 현재 약관 버전으로 1회 재요청. 기존 회원 미동의는 로그인 후 자동 동의.
  async function loginWithGoogle(credential) {
    showLoginErr("");
    let r = await call("POST", "/api/auth/google", { idToken: credential }, { auth: false });
    if (r.status === 428 && r.json?.currentVersion) {
      r = await call("POST", "/api/auth/google", { idToken: credential, agreedTermsVersion: r.json.currentVersion }, { auth: false });
    }
    if (r.status !== 200 || !r.json?.accessToken) { showLoginErr("로그인 실패 " + r.status + " — 로그 참고"); setBadge("sLogin", "실패 " + r.status, "err"); return; }
    api.setTokens({ accessToken: r.json.accessToken, refreshToken: r.json.refreshToken });
    if (r.json.termsAgreed === false) {
      const st = await call("GET", "/api/members/me/terms");
      if (st.status === 200 && !st.json?.termsAgreed) await call("POST", "/api/members/me/terms/agree", { termsVersion: st.json.currentVersion });
    }
    renderLogin();
    loadFiles();
  }
  $("btnLogout").onclick = async () => {
    const t = api.getTokens();
    if (t?.refreshToken) await call("POST", "/api/auth/logout", { refreshToken: t.refreshToken });
    api.clear();
    renderLogin();
  };

  // 설정은 첫 표시 때 1회 — 이 탭이 보일 때마다 GIS 버튼을 자기 컨테이너에 재마운트한다(auth.js 주석 참고).
  async function mountLogin() {
    if (!config) {
      const r = await call("GET", "/api/dev/config", undefined, { auth: false, quiet: true });
      if (r.status !== 200 || !r.json?.googleClientId) { $("gsi").textContent = "설정 조회 실패 " + r.status + " — 게이트(app.dev-api.enabled) 확인"; return; }
      config = r.json;
      renderModelSelect(config.summaryModels || []);
    }
    window.mountGoogleLogin({ clientId: config.googleClientId, container: $("gsi"), onIdToken: loginWithGoogle });
  }
  document.addEventListener("dev:tab-shown", e => { if (e.detail?.tab === "previews") mountLogin(); });

  /* ---------- 파일 목록 → 4개 카드의 select ---------- */
  async function loadFiles() {
    const type = $("fileType").value;
    setBadge("sFiles", "조회 중…", "wait");
    const r = await call("GET", "/api/dev/workbench/files?fileType=" + encodeURIComponent(type));
    if (r.status !== 200 || !Array.isArray(r.json?.files)) {
      setBadge("sFiles", "실패 " + r.status, "err");
      $("fileCount").textContent = "";
      return;
    }
    files = r.json.files; filesType = type;
    setBadge("sFiles", `${type} · ${files.length}개`, "ok");
    $("fileCount").textContent = files.length ? "" : "해당 형식 파일 없음 — 서버 워크플로우 탭 4단계나 앱에서 업로드 후 새로고침";
    CARDS.forEach(refreshFileSelect);
  }
  $("btnFiles").onclick = loadFiles;
  $("fileType").onchange = () => { if (loggedIn()) loadFiles(); };
  function fileOption(f) {
    const kb = typeof f.fileSize === "number" ? (f.fileSize / 1024).toFixed(1) + "KB" : "?";
    return `<option value="${esc(f.fileId)}">${esc(f.name)} · ${kb} · ${esc((f.createdAt || "").slice(0, 10))}</option>`;
  }
  function refreshFileSelect(card) {
    const sel = $(card + "FileSelect");
    const prev = sel.value;
    sel.innerHTML = `<option value="">파일 선택 (${esc(filesType)} ${files.length}개)</option>` + files.map(fileOption).join("");
    // 새 목록이 오면 마지막 항목을 자동 선택해 바로 실행할 수 있게 한다(이전 선택이 남아 있으면 유지)
    sel.value = files.some(f => f.fileId === prev) ? prev : (files.at(-1)?.fileId ?? "");
    updateButtons();
  }
  // 카드별 fileId — 직접 입력이 비어 있지 않으면 그 값이 select보다 우선
  function fileIdOf(card) { return $(card + "FileIdInput").value.trim() || $(card + "FileSelect").value; }
  function summaryModelId() { return $("stackedModelInput").value.trim() || $("stackedModelSelect").value; }
  function updateButtons() {
    const li = loggedIn();
    $("btnSplit").disabled = !(li && fileIdOf("split"));
    $("btnStacked").disabled = !(li && fileIdOf("stacked") && summaryModelId());
    $("btnPdfSplit").disabled = !(li && fileIdOf("pdfSplit"));
    $("btnTokenCount").disabled = !(li && fileIdOf("tokenCount"));
  }
  CARDS.forEach(card => { $(card + "FileSelect").onchange = updateButtons; $(card + "FileIdInput").oninput = updateButtons; });
  $("stackedModelSelect").onchange = updateButtons;
  $("stackedModelInput").oninput = updateButtons;
  function renderModelSelect(models) {
    $("stackedModelSelect").innerHTML = models.length
      ? models.map((m, i) => `<option value="${esc(m)}"${i === 0 ? " selected" : ""}>${esc(m)}</option>`).join("")
      : '<option value="">(설정 summaryModels 비어 있음 — 직접 입력)</option>';
    updateButtons();
  }

  /* ---------- 4.5 분할 미리보기 ---------- */
  $("btnSplit").onclick = async () => {
    const fileId = fileIdOf("split");
    if (!fileId) { setBadge("sSplit", "fileId를 입력하세요", "err"); return; }
    setBadge("sSplit", "분할 중…", "wait");
    const body = { fileId };
    const minChars = num("splitMinInput"), maxChars = num("splitMaxInput"), forceMergeChars = num("splitForceInput");
    if (minChars !== undefined) body.minChars = minChars;
    if (maxChars !== undefined) body.maxChars = maxChars;
    if (forceMergeChars !== undefined) body.forceMergeChars = forceMergeChars;
    const r = await call("POST", "/api/dev/previews/split", body);
    if (r.status !== 200 || !Array.isArray(r.json?.chunks)) { setBadge("sSplit", "실패 " + r.status, "err"); $("splitResult").innerHTML = preBlock(r.text); return; }
    const chunks = r.json.chunks;
    setBadge("sSplit", `${chunks.length}개 chunk`, "ok");
    $("splitResult").innerHTML = chunks.map((c, i) => `
      <div class="q"><span class="qtype">#${i + 1}</span> <span class="muted">${c.text.length}자</span>
        <pre>${esc(c.text)}</pre></div>`).join("") || '<p class="muted">chunk 없음</p>';
  };

  /* ---------- 4.6 적층(롤링 요약) 생성 실험 ---------- */
  $("btnStacked").onclick = async () => {
    const fileId = fileIdOf("stacked"), modelId = summaryModelId();
    if (!fileId || !modelId) { setBadge("sStacked", "fileId·모델을 입력하세요", "err"); return; }
    setBadge("sStacked", "적층 생성 중… (수 분 걸릴 수 있음)", "wait");
    $("stackedResult").innerHTML = "";
    const startedAt = Date.now();
    const timer = setInterval(() => { $("stackedTimer").textContent = `${Math.round((Date.now() - startedAt) / 1000)}초 경과`; }, 1000);
    // 분할 미리보기 카드의 병합 크기 값을 그대로 사용 — 미리보기에서 본 분할과 동일하게 적층
    const r = await call("POST", "/api/dev/previews/stacked-generate", { fileId, summaryModelId: modelId,
      minChars: num("splitMinInput"), maxChars: num("splitMaxInput"), forceMergeChars: num("splitForceInput") });
    clearInterval(timer);
    $("stackedTimer").textContent = `${Math.round((Date.now() - startedAt) / 1000)}초 소요`;
    if (r.status !== 200 || !Array.isArray(r.json?.quizzes)) { setBadge("sStacked", "실패 " + r.status, "err"); $("stackedResult").innerHTML = preBlock(r.text); return; }
    const { chunkCount, segmentCount, quizzes, steps = [], boundaries = [] } = r.json;
    setBadge("sStacked", `청크 ${chunkCount} · 세그먼트 ${segmentCount} · 요약 ${steps.length}단계 · 문항 ${quizzes.length}`, "ok");
    const boundariesHtml = boundaries.length ? `
      <details><summary>경계 판정 기록 (${boundaries.filter(b => b.boundary).length}개 경계 / ${boundaries.length}회 판정)</summary>
        <pre>${boundaries.map(b => `청크#${b.chunkIndex + 1}  sim=${b.similarity.toFixed(4)}` +
          (b.baselineMean != null ? `  기준선=${b.baselineMean.toFixed(4)}  임계=${b.threshold.toFixed(4)}  → ${b.boundary ? "✂ 경계" : "계속"}` : "  (기준선 미형성 — 편입만)")).join("\n")}</pre>
      </details>` : "";
    const stepsHtml = steps.map(s => `
      <details><summary>[seg ${s.segment}] 요약 ${s.step}단계 — ${esc(s.modelId)} · in≈${s.inputTokens}tok · out≈${s.outputTokens}tok · ${s.durationMs}ms</summary>
        <pre>${esc(s.summary)}</pre></details>`).join("");
    const quizHtml = quizzes.map((q, i) => `
      <div class="q"><span class="qtype">Q${i + 1}</span> ${esc(q.question)}
        <ul>${(q.choices || []).map(c => `<li${c === q.answer ? ' class="answer"' : ""}>${esc(c)}</li>`).join("")}</ul></div>`).join("");
    $("stackedResult").innerHTML = boundariesHtml
      + (steps.length ? `<h3>단계별 요약</h3>${stepsHtml}` : '<p class="muted">청크 1개 — 요약 생략, 원문으로 바로 생성됨</p>')
      + `<h3>생성 문항 (세그먼트 합집합)</h3>${quizHtml || '<p class="muted">문항 없음</p>'}`;
  };

  /* ---------- 4.7 PDF 분할 미리보기 ---------- */
  $("btnPdfSplit").onclick = async () => {
    const fileId = fileIdOf("pdfSplit");
    if (!fileId) { setBadge("sPdfSplit", "fileId를 입력하세요", "err"); return; }
    setBadge("sPdfSplit", "분할 중…", "wait");
    const body = { fileId };
    const maxSliceBytes = num("pdfSplitBudgetInput"), pagesPerSlice = num("pdfSplitPagesInput");
    if (maxSliceBytes !== undefined) body.maxSliceBytes = maxSliceBytes;
    if (pagesPerSlice !== undefined) body.pagesPerSlice = pagesPerSlice;
    const r = await call("POST", "/api/dev/previews/pdf-split", body);
    if (r.status !== 200 || !Array.isArray(r.json?.slices)) { setBadge("sPdfSplit", "실패 " + r.status, "err"); $("pdfSplitResult").innerHTML = preBlock(r.text); return; }
    const slices = r.json.slices;
    setBadge("sPdfSplit", `${slices.length}개 slice`, "ok");
    const head = `<p class="muted">previewId: <code>${esc(r.json.previewId)}</code> — 파생 PDF·manifest가 S3 chunkingfile 프리픽스에 저장됨</p>`;
    const scanHint = slices.every(c => !c.previewText)
      ? '<p class="muted">⚠ 추출된 텍스트가 없습니다 — 이미지 기반 PDF(스캔·PPT 내보내기)로 보입니다. 내용은 부분 PDF를 모델이 직접 파싱하는 후속 단계에서 접근합니다.</p>' : "";
    $("pdfSplitResult").innerHTML = head + scanHint + (slices.map((c, i) => `
      <div class="q"><span class="qtype">#${i + 1}</span>
        <span class="muted">p.${c.pageStart}–${c.pageEnd} · PDF ${Number(c.pdfByteSize).toLocaleString()}B · 텍스트 ${c.textByteSize}B</span>
        <div class="muted">└ <code>${esc(c.s3Key)}</code></div>
        <pre>${esc(c.previewText)}</pre></div>`).join("") || '<p class="muted">slice 없음</p>');
  };

  /* ---------- 4.8 입력 토큰 계산 미리보기 ---------- */
  $("btnTokenCount").onclick = async () => {
    const fileId = fileIdOf("tokenCount");
    if (!fileId) { setBadge("sTokenCount", "fileId를 입력하세요", "err"); return; }
    setBadge("sTokenCount", "계산 중…", "wait");
    const body = { fileId };
    const modelId = $("tokenCountModelInput").value.trim(), userPrompt = $("tokenCountPromptInput").value.trim();
    if (modelId) body.modelId = modelId;
    if (userPrompt) body.userPrompt = userPrompt;
    const r = await call("POST", "/api/dev/previews/token-count", body);
    if (r.status !== 200 || typeof r.json?.inputTokens !== "number") { setBadge("sTokenCount", "실패 " + r.status, "err"); $("tokenCountResult").innerHTML = preBlock(r.text); return; }
    setBadge("sTokenCount", `${r.json.inputTokens.toLocaleString()} 토큰`, "ok");
    $("tokenCountResult").innerHTML = `
      <div class="q"><span class="qtype">입력 토큰</span> <strong>총 ${r.json.inputTokens.toLocaleString()}</strong>
        <span class="muted"> · 텍스트 ${Number(r.json.textTokens).toLocaleString()} · 이미지 ${Number(r.json.imageTokens).toLocaleString()}
        · 모델: <code>${esc(r.json.modelId)}</code></span></div>`;
  };

  /* ---------- 초기화 ---------- */
  renderLogin();
  mountLogin(); // 페이지 로드 때 미리 마운트 — 숨긴 탭에서도 구글 iframe이 미리 로드돼 탭을 열면 바로 완성된 버튼이 보인다(auth.js 참고)
  if (loggedIn()) loadFiles();
})();
