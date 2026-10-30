/* 문득 개발자 콘솔 — 재생성 테스트 탭 (DEV-634).
 * 약점 기반 퀴즈 재생성을 한 화면에서 반복한다: 세트 고르기 → 개념별 오답 개수로 모의 풀이(리포트) → 약점 재생성 →
 * 이전/재생성 세트 비교. 이 IIFE는 #tab-regen 안의 DOM만 만진다.
 * 토큰은 서버 워크플로우 탭과 같은 저장 키(dev.e2e.tokens)를 써서 한 번 로그인하면 두 탭 모두 쓴다.
 * 로그인 클라이언트 ID는 GET /api/dev/config 의 googleClientId 를 쓴다(하드코딩 없음).
 */
(function () {
  "use strict";
  const section = document.getElementById("tab-regen");
  const $ = id => section.querySelector("#rg-" + id);
  const api = window.createApiClient({ storageKey: "dev.e2e.tokens", logEl: $("log") });
  const tokens = () => api.getTokens();
  const loggedIn = () => !!tokens()?.accessToken;

  // 공유 토큰은 다른 탭에서 받아 둔 지 오래돼 만료돼 있기 쉽다 — 인증 요청이 401 이면 refresh 로 1회 재발급해 다시 보낸다.
  // 재발급도 실패하면(회전형 refresh 가 이미 쓰였거나 만료) 토큰을 지우고 로그인 전 상태로 돌린다.
  let refreshing = null;
  async function refreshTokens() {
    if (!refreshing) {
      refreshing = (async () => {
        const r = await api.call("POST", "/api/auth/refresh", { refreshToken: tokens()?.refreshToken }, { auth: false });
        if (r.status === 200 && r.json?.accessToken) {
          api.setTokens({ accessToken: r.json.accessToken, refreshToken: r.json.refreshToken });
          return true;
        }
        api.clear(); renderLogin();
        return false;
      })().finally(() => { refreshing = null; });
    }
    return refreshing;
  }
  async function call(method, path, body, opts = {}) {
    const r = await api.call(method, path, body, opts);
    if (r.status !== 401 || opts.auth === false || !tokens()?.refreshToken) return r;
    return (await refreshTokens()) ? api.call(method, path, body, opts) : r;
  }

  let config = null;            // /api/dev/config 응답 (첫 표시 때 1회)
  // 탭 상태 — 전부 서버에서 다시 받을 수 있는 값만 둔다(브라우저를 닫아도 목록·이력이 같게)
  const state = {
    folders: [],                // GET /api/quiz-folders
    folderId: null,             // 선택한 폴더
    folder: null,               // dev 조회의 folder{regeneratedAt, activeRegenerationJobId, inProgressCycle}
    quizzes: [],                // dev 조회의 활성 문항(개념 포함)
    reports: [],                // GET /api/reviews/reports?folderId= (cycleNo 오름차순)
    details: {},                // reportId → 리포트 상세 캐시
    selectedReportId: null,
    pair: null,                 // 비교 쌍 {left: reportId, right: reportId|null}
  };

  /* ---------- 공용 ---------- */
  function esc(s) { const d = document.createElement("div"); d.textContent = s ?? ""; return d.innerHTML; }
  function setBadge(id, text, cls) { const b = $(id); b.textContent = text; b.className = "badge" + (cls ? " " + cls : ""); }
  function setEnabled(ids, on) { ids.forEach(id => { $(id).disabled = !on; }); }
  function decodeJwt(t) {
    try { return JSON.parse(atob(t.split(".")[1].replace(/-/g, "+").replace(/_/g, "/"))); } catch (e) { return null; }
  }
  function errDetail(r) { return r.json?.detail || r.json?.title || r.text || ""; }
  function fmtTime(iso) {
    if (!iso) return "";
    const d = new Date(iso);
    const p = n => String(n).padStart(2, "0");
    return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
  }
  $("btnClearLog").onclick = () => { $("log").innerHTML = '<p class="muted">아직 요청 없음</p>'; };

  /* ---------- 로그인 ---------- */
  function renderLogin() {
    const li = loggedIn();
    setEnabled(["btnLogout", "btnPremiumOn", "btnPremiumOff", "btnGenerate"], li);
    if (!li) {
      $("who").textContent = "로그인 전";
      setBadge("s1", "미완료");
      setBadge("premium", "-");
      $("premiumNote").textContent = "";
      return;
    }
    const p = decodeJwt(tokens().accessToken) || {};
    $("who").textContent = "회원 ID(sub): " + (p.sub ?? "?");
    setBadge("s1", "로그인됨", "ok");
  }

  async function loginWithGoogle(credential) {
    const r = await call("POST", "/api/auth/google", { idToken: credential }, { auth: false });
    if (r.status === 200 && r.json?.accessToken) {
      api.setTokens({ accessToken: r.json.accessToken, refreshToken: r.json.refreshToken });
      await onLoggedIn();
      return;
    }
    // 신규 가입(428 약관 동의)은 서버 워크플로우 탭의 1.5단계가 처리한다 — 여기서는 흐름을 복제하지 않는다
    if (r.status === 428) { setBadge("s1", "신규 가입은 서버 워크플로우 탭에서 약관 동의 후 진행", "err"); return; }
    setBadge("s1", "로그인 실패 " + r.status, "err");
  }
  $("btnLogout").onclick = async () => {
    await call("POST", "/api/auth/logout", { refreshToken: tokens().refreshToken });
    api.clear();
    renderLogin();
  };

  // 설정은 첫 표시 때 1회 — 이 탭이 보일 때마다 GIS 버튼을 자기 컨테이너에 재마운트한다(auth.js 주석 참고).
  async function mountLogin() {
    if (!config) {
      const r = await call("GET", "/api/dev/config", undefined, { auth: false, quiet: true });
      if (r.status !== 200 || !r.json?.googleClientId) {
        $("gsi").textContent = "설정 조회 실패 " + r.status + " — 게이트(app.dev-api.enabled) 확인";
        return;
      }
      config = r.json;
    }
    window.mountGoogleLogin({ clientId: config.googleClientId, container: $("gsi"),
      onIdToken: credential => loginWithGoogle(credential) });
  }

  async function onLoggedIn() {
    renderLogin();
    await Promise.all([loadPremium(), loadFolders()]);
  }

  /* ---------- 프리미엄 토글 (dev 전용: GET/PUT /api/dev/workbench/regen/premium) ---------- */
  async function loadPremium() {
    if (!loggedIn()) return;
    const r = await call("GET", "/api/dev/workbench/regen/premium", undefined, { quiet: true });
    renderPremium(r);
  }
  function renderPremium(r) {
    if (r.status === 404) {
      setBadge("premium", "토글 비활성", "err");
      $("premiumNote").textContent = "app.dev-api.premium-toggle.enabled 가 꺼져 있습니다(dev 프로파일에서만 켜짐).";
      setEnabled(["btnPremiumOn", "btnPremiumOff"], false);
      return;
    }
    if (r.status !== 200) { setBadge("premium", "조회 실패 " + r.status, "err"); return; }
    const p = r.json;
    if (p.premium) {
      setBadge("premium", "프리미엄 · ~" + fmtTime(p.expiresAt), "ok");
      $("premiumNote").textContent = p.store === "DEV_TOGGLE" ? "dev 토글로 켠 구독" : "실제 구독(store: " + p.store + ")";
    } else {
      setBadge("premium", "무료", "wait");
      $("premiumNote").textContent = "비교 열·반복 재생성은 프리미엄이 필요합니다 — 켜기를 누르세요.";
    }
  }
  async function togglePremium(enabled) {
    const r = await call("PUT", "/api/dev/workbench/regen/premium", { enabled });
    renderPremium(r);
  }
  $("btnPremiumOn").onclick = () => togglePremium(true);
  $("btnPremiumOff").onclick = () => togglePremium(false);


  /* ---------- 퀴즈 세트 목록 (GET /api/quiz-folders) ---------- */
  async function loadFolders() {
    if (!loggedIn()) return;
    const r = await call("GET", "/api/quiz-folders", undefined, { quiet: true });
    if (r.status !== 200) { $("folderList").innerHTML = `<p class="err">목록 조회 실패 ${r.status} ${esc(errDetail(r))}</p>`; return; }
    state.folders = (r.json?.folders || []).filter(f => !f.example);
    renderFolders();
  }
  function renderFolders() {
    if (!state.folders.length) { $("folderList").innerHTML = '<p class="muted">폴더 없음 — 위에서 파일을 올려 생성하세요</p>'; return; }
    $("folderList").innerHTML = state.folders.map(f => `
      <div class="rg-item${f.folderId === state.folderId ? " on" : ""}" data-id="${esc(f.folderId)}">${esc(f.name)}
        <small>${esc(f.folderId.slice(0, 8))}… · ${f.quizCount}문항 · ${esc(fmtTime(f.updatedAt))}</small></div>`).join("");
    $("folderList").querySelectorAll(".rg-item").forEach(el => { el.onclick = () => selectFolder(el.dataset.id); });
  }
  // 폴더 선택 — dev 조회(활성 문항+개념, 폴더 상태)와 리포트 목록을 받아 오른쪽 카드를 다시 그린다
  async function selectFolder(folderId) {
    state.folderId = folderId;
    state.selectedReportId = null; state.pair = null; state.details = {};
    renderFolders();
    const [f, rp] = await Promise.all([
      call("GET", "/api/dev/workbench/regen/folders/" + encodeURIComponent(folderId), undefined, { quiet: true }),
      call("GET", "/api/reviews/reports?folderId=" + encodeURIComponent(folderId), undefined, { quiet: true }),
    ]);
    if (f.status !== 200) { setBadge("setBadge", "조회 실패 " + f.status, "err"); $("set").innerHTML = `<p class="err">${esc(errDetail(f))}</p>`; return; }
    state.folder = f.json.folder; state.quizzes = f.json.quizzes || [];
    state.reports = (rp.status === 200 ? rp.json?.reports || [] : []).slice().sort((a, b) => a.cycleNo - b.cycleNo);
    await renderAll();   // 상세 캐시까지 끝나야 호출자가 리포트를 고르거나 배지를 덮어써도 뒤집히지 않는다
  }
  async function renderAll() {
    renderSet();
    await loadDetails();
    renderHistory();
    renderRegen();
    renderCompare();
  }

  /* ---------- 비교 — 이전 ↔ 재생성 ---------- */
  // 열 재료: 리포트 열은 그 회독에서 푼 문항(정오답·고른 보기, 삭제돼도 남음), 현재 세트 열은 dev 조회의 활성 문항
  function columnFor(source, weakNames) {
    if (source.type === "current") {
      return { title: "현재 활성 세트", subtitle: `${state.quizzes.length}문항 · 아직 안 풂`,
        rows: state.quizzes.map(q => ({ question: q.question, choices: q.choices || [], answer: q.answer,
          conceptName: q.conceptName, correct: null, selectedChoice: null, weak: weakNames.has(q.conceptName) })) };
    }
    const d = state.details[source.reportId];
    const r = state.reports.find(x => x.reportId === source.reportId);
    if (!d || d.access !== "FULL") {
      return { title: `${r?.cycleNo ?? "?"}회독 리포트`, subtitle: "열람 제한(TEASER) — 프리미엄을 켜면 문항이 보입니다", rows: [] };
    }
    return { title: `${d.cycleNo}회독 리포트 문항`, subtitle: `${d.correctCount}/${d.totalCount} 정답`,
      rows: (d.quizResults || []).map(q => ({ question: q.question, choices: q.choices || [],
        answer: (q.choices || [])[q.answerNumber] ?? null, conceptName: q.name, correct: q.correct,
        selectedChoice: q.selectedChoice, weak: weakNames.has(q.name) })) };
  }
  // 약점 개념 = 왼쪽(기준) 리포트에서 오답이 있던 개념. 재생성 세트는 개념 행이 새로 생기므로 id 가 아닌 이름으로 맞춘다
  function weakNamesOf(reportId) {
    const d = state.details[reportId];
    return new Set(d?.access === "FULL" ? (d.quizResults || []).filter(q => !q.correct).map(q => q.name) : []);
  }
  function pairsAvailable() {
    const marks = regenerationMarks();
    return state.reports.filter(r => marks.get(r.reportId)?.regenerated).map(r => {
      const i = state.reports.indexOf(r), next = state.reports[i + 1];
      return { key: r.reportId, seq: marks.get(r.reportId).seq, left: { type: "report", reportId: r.reportId },
        right: next ? { type: "report", reportId: next.reportId } : { type: "current" },
        label: `${r.cycleNo}회독 세트 ↔ 재생성 #${marks.get(r.reportId).seq}` };
    });
  }
  let compareMode = null;        // 선택한 쌍 key 또는 "all"
  let choicesOpen = true;        // 보기(선지) 펼침 — 기본 펼침, 버튼으로 전체 온/오프, 행 클릭은 그 행만 토글
  function renderCompare() {
    const pairs = pairsAvailable();
    if (!pairs.length) { $("compare").innerHTML = '<p class="muted">재생성이 한 번 이상 된 폴더에서 표시됩니다</p>'; return; }
    if (state.pair?.left && pairs.some(p => p.key === state.pair.left)) { compareMode = state.pair.left; state.pair = null; }
    if (!compareMode || (compareMode !== "all" && !pairs.some(p => p.key === compareMode))) compareMode = pairs[pairs.length - 1].key;
    const tabs = [...pairs.map(p => ({ key: p.key, label: p.label })), { key: "all", label: "세 열 모두" }];
    let columns;
    if (compareMode === "all") {
      // 회독 순 리포트 열 … + 현재 세트 열(최대 4열) — 약점 배지는 바로 앞 열 기준
      const sources = [...state.reports.map(r => ({ type: "report", reportId: r.reportId })), { type: "current" }].slice(-4);
      columns = sources.map((src, i) => columnFor(src, i > 0 && sources[i - 1].type === "report" ? weakNamesOf(sources[i - 1].reportId) : new Set()));
    } else {
      const p = pairs.find(x => x.key === compareMode);
      const weak = weakNamesOf(p.left.reportId);
      const left = columnFor(p.left, new Set()), right = columnFor(p.right, weak);
      left.title = `이전 — ${left.title} (지금은 삭제됨)`;
      right.title = `재생성 #${p.seq} — ${right.title}`;
      columns = [left, right];
    }
    $("compare").innerHTML = `
      <div class="row rg-tabs">${tabs.map(t => `<button class="small${t.key === compareMode ? " primary" : ""}" data-mode="${esc(t.key)}">${esc(t.label)}</button>`).join("")}
        <span class="grow"></span>
        <button id="rg-btnChoices" class="small">${choicesOpen ? "보기 접기" : "보기 펼치기"}</button></div>
      ${renderCompareGrid(columns)}`;
    $("compare").querySelectorAll(".rg-tabs button[data-mode]").forEach(b => { b.onclick = () => { compareMode = b.dataset.mode; renderCompare(); }; });
    $("btnChoices").onclick = () => { choicesOpen = !choicesOpen; renderCompare(); };
    $("compare").querySelectorAll(".rg-q").forEach(el => { el.onclick = () => el.classList.toggle("open"); });
  }
  // 개념을 줄로 잡고 열마다 그 개념의 문항을 나란히 둔다 — 같은 개념이 왼쪽·오른쪽에서 같은 높이에 보이게.
  // 줄 순서: 첫 열에 나온 순서 → 뒤 열에만 있는 개념은 뒤에. 약점 배지는 어느 열이든 약점이면 머리글에 한 번.
  function conceptRows(columns) {
    const order = [];
    const byName = new Map();
    columns.forEach((col, ci) => {
      for (const q of col.rows) {
        const name = q.conceptName ?? "(개념 없음)";
        if (!byName.has(name)) { byName.set(name, { name, weak: false, cells: columns.map(() => []) }); order.push(name); }
        const row = byName.get(name);
        row.cells[ci].push(q);
        row.weak = row.weak || !!q.weak;
      }
    });
    return order.map(n => byName.get(n));
  }
  function renderQuestion(q) {
    return `
        <div class="rg-q${choicesOpen ? " open" : ""}">
          <div>${esc(q.question)}</div>
          <small>${q.correct === null ? "아직 안 풂" : q.correct ? '<span class="rg-right">정답</span>' : `<span class="rg-wrong-t">오답</span> (고른 보기: ${esc(q.selectedChoice ?? "-")})`}</small>
          <ol class="choices">${q.choices.map(c => `<li${c === q.answer ? ' class="rg-answer"' : ""}>${esc(c)}</li>`).join("")}</ol>
        </div>`;
  }
  function renderCompareGrid(columns) {
    const n = columns.length;
    const head = columns.map(col => `<div class="rg-cell rg-colhead"><h5>${esc(col.title)}</h5><small class="muted">${esc(col.subtitle)}</small></div>`).join("");
    const body = conceptRows(columns).map(row => `
      <div class="rg-group-head" style="grid-column: 1 / -1">${esc(row.name)}
        <span class="muted">${row.cells.map(c => c.length).join(" · ")}문항</span>${row.weak ? ' <span class="badge wait">약점</span>' : ""}</div>
      ${row.cells.map(cell => `<div class="rg-cell">${cell.map(renderQuestion).join("") || '<p class="muted">—</p>'}</div>`).join("")}`).join("");
    return `<div class="rg-grid" style="grid-template-columns: repeat(${n}, minmax(260px, 1fr))">${head}${body || '<p class="muted">문항 없음</p>'}</div>`;
  }

  /* ---------- 현재 세트: 개념별 오답 개수 표 + 모의 풀이 ---------- */
  const NO_CONCEPT = "__none__";
  // 주제 순(문항 순서 유지) → 개념 순으로 묶는다. 개념 없는 문항은 맨 아래 한 그룹(오답 입력 불가 — 약점 판정에 안 들어감)
  function groupByConcept(quizzes) {
    const groups = new Map();
    for (const q of quizzes) {
      const key = q.conceptId || NO_CONCEPT;
      if (!groups.has(key)) {
        groups.set(key, { key, topicTitle: q.topicTitle, conceptName: q.conceptName, conceptId: q.conceptId, quizzes: [] });
      }
      groups.get(key).quizzes.push(q);
    }
    const list = Array.from(groups.values());
    const none = list.find(g => g.key === NO_CONCEPT);
    return none ? [...list.filter(g => g !== none), none] : list;
  }
  // 오답으로 풀 문항 집합 — 개념 표에서 문항마다 체크박스(체크 = 오답)로 고른다. 기본은 전부 정답
  const wrongIds = new Set();
  function renderSet() {
    const groups = groupByConcept(state.quizzes);
    const activeIds = new Set(state.quizzes.map(q => q.quizId));
    for (const id of [...wrongIds]) { if (!activeIds.has(id)) wrongIds.delete(id); }
    setBadge("setBadge", `${state.quizzes.length}문항 · 개념 ${groups.filter(g => g.key !== NO_CONCEPT).length}개`, state.quizzes.length ? "ok" : "err");
    const inProgress = state.folder?.inProgressCycle;
    const head = `<p class="muted">${esc(state.folder?.name ?? "")} · ${inProgress ? `${inProgress.cycleNo}회독 진행 중` : "회독 시작 전"}
      · 리포트 ${state.reports.length}건 · 마지막 재생성 ${state.folder?.regeneratedAt ? esc(fmtTime(state.folder.regeneratedAt)) : "없음"}</p>`;
    if (!state.quizzes.length) { $("set").innerHTML = head + '<p class="err">활성 문항이 없습니다</p>'; return; }
    // 문항마다 한 줄 — 개념 칸·미리보기 칸은 그 개념의 첫 줄에 rowspan 으로 한 번만
    const rows = groups.map(g => {
      const none = g.key === NO_CONCEPT;
      const label = none ? '<span class="muted">(개념 없음)</span>' : `${esc(g.topicTitle ?? "-")} › <strong>${esc(g.conceptName ?? "-")}</strong>`;
      const n = g.quizzes.length;
      return g.quizzes.map((q, i) => `<tr data-key="${esc(g.key)}"${i === 0 ? ' class="rg-first"' : ""}>
        ${i === 0 ? `<td rowspan="${n}">${label}<br><small class="muted">${n}문항</small></td>` : ""}
        <td class="rg-question">${esc(q.question)}</td>
        <td><label class="rg-check"><input type="checkbox" data-id="${esc(q.quizId)}"${wrongIds.has(q.quizId) ? " checked" : ""}${none ? " disabled" : ""}>오답</label></td></tr>`).join("");
    }).join("");
    $("set").innerHTML = head + `
      <p class="muted">문항의 체크박스를 <strong>누르면 오답</strong>, 안 누르면 정답으로 풀어요(기본 전부 정답).
      문항 전부를 풀어 한 바퀴를 끝내면 리포트가 생겨요.</p>
      <div class="table-wrap"><table class="rg-table">
        <thead><tr><th>주제 › 개념</th><th>문항</th><th>오답</th></tr></thead>
        <tbody>${rows}</tbody>
        <tfoot><tr><th>합계</th><th>${state.quizzes.length}문항</th><th id="rg-wrongTotal"></th></tr></tfoot>
      </table></div>
      <div class="row">
        <button id="rg-btnAllRight" class="small">전부 정답</button>
        <button id="rg-btnAllWrong" class="small">전부 오답</button>
        <label class="inline">오답 <input id="rg-randomCount" type="number" min="0" max="${state.quizzes.length}" value="${Math.min(5, state.quizzes.length)}" style="width:4.5rem"> 개</label>
        <button id="rg-btnRandom" class="small">랜덤 선택</button>
        <button id="rg-btnAuto" class="small primary">랜덤 오답 → 풀이 → 재생성 한 번에</button>
      </div>
      <div class="row">
        <button id="rg-btnSolve" class="primary">모의 풀이 실행 → 리포트</button>
        <span id="rg-solveBadge" class="badge">대기</span>
      </div>
      <p id="rg-solveWarn" class="muted"></p>`;
    $("set").querySelectorAll(".rg-check input").forEach(input => {
      input.onchange = () => {
        if (input.checked) wrongIds.add(input.dataset.id); else wrongIds.delete(input.dataset.id);
        updatePreview();
      };
    });
    $("btnAllRight").onclick = () => { setAllWrong(false); };
    $("btnAllWrong").onclick = () => { setAllWrong(true); };
    $("btnRandom").onclick = () => { pickRandomWrong(Number($("randomCount").value) || 0); };
    $("btnAuto").onclick = () => { runAuto(Number($("randomCount").value) || 0); };
    $("btnSolve").onclick = runMockSolve;
    updatePreview();
  }
  // 개념 있는 문항 중 n개를 무작위로 오답으로 고른다(나머지는 정답)
  function pickRandomWrong(n) {
    const candidates = state.quizzes.filter(q => q.conceptId);
    for (let i = candidates.length - 1; i > 0; i--) {   // Fisher–Yates
      const j = Math.floor(Math.random() * (i + 1));
      [candidates[i], candidates[j]] = [candidates[j], candidates[i]];
    }
    const chosen = new Set(candidates.slice(0, Math.max(0, Math.min(n, candidates.length))).map(q => q.quizId));
    wrongIds.clear();
    chosen.forEach(id => wrongIds.add(id));
    $("set").querySelectorAll(".rg-check input:not([disabled])").forEach(input => { input.checked = chosen.has(input.dataset.id); });
    updatePreview();
  }
  // 랜덤 오답 n개 → 모의 풀이 → 새 리포트 선택 → 재생성 가능하면 바로 시작(폴링은 재생성 카드가 이어받는다)
  async function runAuto(n) {
    pickRandomWrong(n);
    await runMockSolve();
    const d = state.details[state.selectedReportId];
    if (!d) { setBadge("solveBadge", "리포트를 못 골라 재생성 생략", "err"); return; }
    if (d.regenerate === "LOCKED" && d.trialAvailable) {
      const r = await call("POST", "/api/reviews/reports/" + encodeURIComponent(d.reportId) + "/free-trial");
      if (r.status < 300) { delete state.details[d.reportId]; await loadDetails(); renderRegen(); }
    }
    const btn = $("btnRegenerate");
    if (btn && !btn.disabled) btn.click();
    else setBadge("regenBadge", "재생성 불가 — " + (state.details[state.selectedReportId]?.regenerate ?? "?"), "err");
  }
  function setAllWrong(wrong) {
    for (const g of groupByConcept(state.quizzes)) {
      if (g.key === NO_CONCEPT) continue;
      g.quizzes.forEach(q => { if (wrong) wrongIds.add(q.quizId); else wrongIds.delete(q.quizId); });
    }
    $("set").querySelectorAll(".rg-check input:not([disabled])").forEach(input => { input.checked = wrong; });
    updatePreview();
  }
  function wrongCountOf(group) {
    return group.key === NO_CONCEPT ? 0 : group.quizzes.filter(q => wrongIds.has(q.quizId)).length;
  }
  function updatePreview() {
    let totalWrong = 0;
    for (const g of groupByConcept(state.quizzes)) {
      totalWrong += wrongCountOf(g);
    }
    const total = state.quizzes.length;
    section.querySelector("#rg-wrongTotal").textContent = `정답 ${total - totalWrong} / 오답 ${totalWrong}`;
    $("solveWarn").textContent = totalWrong === 0
      ? "오답 0 → 약점 없음 → 재생성 불가(UNAVAILABLE). 리포트만 만들려면 그대로 실행하세요."
      : "";
  }

  // 풀이 계획: 오답으로 고른 문항은 AGAIN(정답 아닌 첫 보기), 나머지 GOOD(정답 보기). 보기 없는 문항은 selectedChoice null
  function solvePlan() {
    const plan = [];
    for (const g of groupByConcept(state.quizzes)) {
      g.quizzes.forEach(q => {
        const asWrong = g.key !== NO_CONCEPT && wrongIds.has(q.quizId);
        const choice = asWrong ? (q.choices || []).find(c => c !== q.answer) ?? null : q.answer ?? null;
        plan.push({ quizId: q.quizId, body: { grade: asWrong ? "AGAIN" : "GOOD", selectedChoice: choice, source: "APP" } });
      });
    }
    return plan;
  }
  const sleep = ms => new Promise(r => setTimeout(r, ms));
  async function attemptWithRetry(item) {
    for (let n = 0; n < 2; n++) {
      const r = await call("POST", "/api/reviews/cards/" + encodeURIComponent(item.quizId) + "/attempt", item.body, { quiet: n === 0 });
      if (r.status === 204) return true;
    }
    return false;
  }
  async function runMockSolve() {
    const plan = solvePlan();
    if (!plan.length) return;
    $("btnSolve").disabled = true;
    setBadge("solveBadge", "대기 1초…", "wait");
    // 완료 시각·regenerated_at 이 초 단위이고 회독 창 하한이 exclusive 라, 리포트 완료/재생성 직후 같은 초의 풀이는 다음 회독에 안 잡힌다
    await sleep(1000);
    let ok = 0, done = 0;
    const queue = plan.slice();
    // 첫 attempt 는 단독으로 — 회독 시작(folder_report 행 생성)이 동시 요청마다 경합해 유니크 키 경고가 쌓인다
    if (await attemptWithRetry(queue.shift())) ok++;
    done++;
    setBadge("solveBadge", `풀이 중 ${done}/${plan.length}`, "wait");
    const worker = async () => {
      while (queue.length) {
        const item = queue.shift();
        if (await attemptWithRetry(item)) ok++;
        done++;
        setBadge("solveBadge", `풀이 중 ${done}/${plan.length}`, "wait");
      }
    };
    await Promise.all(Array.from({ length: 4 }, worker));
    setBadge("solveBadge", `${ok}/${plan.length} 성공`, ok === plan.length ? "ok" : "err");
    await afterSolve(plan[plan.length - 1]);
    $("btnSolve").disabled = false;
  }
  // 풀이 뒤 리포트 재조회 — 안 늘었으면 2초 뒤 한 번 더, 그래도 없으면 마지막 문항 1건 재attempt 로 완료 재판정을 유도
  async function afterSolve(lastItem) {
    const before = state.reports.length;
    const reload = async () => {
      const rp = await call("GET", "/api/reviews/reports?folderId=" + encodeURIComponent(state.folderId), undefined, { quiet: true });
      state.reports = (rp.status === 200 ? rp.json?.reports || [] : []).slice().sort((a, b) => a.cycleNo - b.cycleNo);
      return state.reports.length > before;
    };
    let grew = await reload();
    if (!grew) { await sleep(2000); grew = await reload(); }
    if (!grew && lastItem) { await attemptWithRetry(lastItem); await sleep(1000); grew = await reload(); }
    if (!grew) { setBadge("solveBadge", "리포트 미생성(로그 확인)", "err"); return; }
    const newest = state.reports[state.reports.length - 1];
    await selectFolder(state.folderId);
    selectReport(newest.reportId);
  }

  /* ---------- 회독·재생성 이력 ---------- */
  // 리포트 상세를 전부 캐시한다(풀이·재생성 뒤 selectFolder 가 비운다). 이력 판정과 비교 열이 quizResults 를 쓴다
  async function loadDetails() {
    const missing = state.reports.filter(r => !state.details[r.reportId]);
    await Promise.all(missing.map(async r => {
      const d = await call("GET", "/api/reviews/reports/" + encodeURIComponent(r.reportId), undefined, { quiet: true });
      if (d.status === 200) state.details[r.reportId] = d.json;
    }));
  }
  function quizIdSet(reportId) {
    const d = state.details[reportId];
    return d?.access === "FULL" ? new Set((d.quizResults || []).map(q => q.quizId)) : null;
  }
  // 재생성 판정 — (i) 연속 리포트 k, k+1 의 quizId 집합이 서로소면 k 뒤에 재생성(세트 전체 교체) (ii) 마지막 리포트는
  // 폴더 regeneratedAt 이 완료 이후면 재생성. 둘 중 하나라도 FULL 이 아니면(무료 TEASER) 판정 못 함 → "프리미엄 필요".
  // 운영 API 는 regeneratedAt 을 안 주고, 최신이 아닌 리포트는 전부 UNAVAILABLE 이라 이 조합으로만 복원된다.
  function regenerationMarks() {
    const marks = new Map();
    let k = 0;
    state.reports.forEach((r, i) => {
      const next = state.reports[i + 1];
      let regenerated = false, reason = null;
      if (next) {
        const a = quizIdSet(r.reportId), b = quizIdSet(next.reportId);
        if (!a || !b) reason = "프리미엄 필요";
        else regenerated = a.size > 0 && b.size > 0 && ![...a].some(id => b.has(id));
      } else if (state.folder?.regeneratedAt && r.completedAt) {
        regenerated = new Date(state.folder.regeneratedAt) >= new Date(r.completedAt);
      }
      if (regenerated) k++;
      marks.set(r.reportId, { regenerated, seq: regenerated ? k : null, reason });
    });
    return marks;
  }
  function renderHistory() {
    if (!state.folderId) return;
    const marks = regenerationMarks();
    const rows = state.reports.map(r => {
      const m = marks.get(r.reportId);
      const tag = m.regenerated ? `→ 재생성 #${m.seq}` : m.reason ? `<span class="err">${esc(m.reason)}</span>` : "재생성 없음";
      return `<div class="rg-item${r.reportId === state.selectedReportId ? " on" : ""}" data-id="${esc(r.reportId)}">
        ${r.cycleNo}회독 · ${r.correctCount}/${r.totalCount}
        <small>${esc(fmtTime(r.completedAt))} · ${tag}</small></div>`;
    });
    const ip = state.folder?.inProgressCycle;
    const activeJob = state.folder?.activeRegenerationJobId;
    rows.push(`<div class="rg-item muted">${ip ? `${ip.cycleNo}회독 · 진행 중` : "다음 회독 아직 시작 안 함"}${activeJob ? ' <span class="badge wait">재생성 진행 중</span>' : ""}</div>`);
    $("historyList").innerHTML = rows.join("") || '<p class="muted">리포트 없음</p>';
    $("historyList").querySelectorAll(".rg-item[data-id]").forEach(el => { el.onclick = () => selectReport(el.dataset.id); });
  }
  function selectReport(reportId) {
    state.selectedReportId = reportId;
    renderHistory();
    renderRegen();
    renderCompare();
  }

  /* ---------- 재생성 카드 (free-trial / regenerate → 잡 폴링) ---------- */
  let regenPollHandle = null;
  function renderRegen() {
    const d = state.details[state.selectedReportId];
    if (!d) { setBadge("regenBadge", "-"); $("regen").innerHTML = '<p class="muted">리포트를 고르면 표시됩니다</p>'; return; }
    const st = d.regenerate;
    const cls = st === "PREMIUM" || st === "FREE_TRIAL" ? "ok" : st === "LOCKED" ? "wait" : "err";
    setBadge("regenBadge", st, cls);
    const why = st === "UNAVAILABLE" ? "불가 — 최신 리포트가 아니거나, 이미 재생성됐거나, 약점(오답 개념)이 없음"
      : st === "LOCKED" ? "무료 회원 — 무료 체험(리포트 열람 + 재생성 1회)을 먼저 쓰거나 프리미엄을 켜세요"
      : st === "FREE_TRIAL" ? "무료 체험으로 1회 재생성 가능" : "프리미엄 — 재생성 가능";
    $("regen").innerHTML = `
      <p class="muted">${d.cycleNo}회독 리포트 · 열람 ${esc(d.access)} · 정답 ${d.correctCount}/${d.totalCount} · ${esc(why)}</p>
      <div class="row">
        <button id="rg-btnFreeTrial" class="small"${st === "LOCKED" && d.trialAvailable ? "" : " disabled"}>무료 체험 (POST …/free-trial)</button>
        <button id="rg-btnRegenerate" class="primary"${st === "PREMIUM" || st === "FREE_TRIAL" ? "" : " disabled"}>약점 재생성 (POST …/regenerate → 202)</button>
        <span id="rg-regenTimer" class="muted"></span>
      </div>
      <p id="rg-regenErr" class="err"></p>`;
    $("btnFreeTrial").onclick = async () => {
      const r = await call("POST", "/api/reviews/reports/" + encodeURIComponent(d.reportId) + "/free-trial");
      if (r.status < 300) { delete state.details[d.reportId]; await loadDetails(); renderRegen(); renderHistory(); renderCompare(); }
      else $("regenErr").textContent = r.status + " " + errDetail(r);
    };
    $("btnRegenerate").onclick = async () => {
      $("btnRegenerate").disabled = true;
      const r = await call("POST", "/api/reviews/reports/" + encodeURIComponent(d.reportId) + "/regenerate");
      if (r.status !== 202 || !r.json?.jobId) { $("regenErr").textContent = r.status + " " + errDetail(r); $("btnRegenerate").disabled = false; return; }
      pollRegeneration(r.json.jobId, d.reportId);
    };
  }
  function pollRegeneration(jobId, sourceReportId) {
    clearInterval(regenPollHandle);
    const t0 = Date.now();
    setBadge("regenBadge", "재생성 중…", "wait");
    regenPollHandle = setInterval(async () => {
      const r = await call("GET", "/api/reviews/jobs/" + encodeURIComponent(jobId), undefined, { quiet: true });
      const j = r.status === 200 ? r.json : { status: "FAILED", errorMessage: "작업 조회 실패 " + r.status };
      const timer = $("regenTimer");
      if (timer) timer.textContent = `경과 ${Math.round((Date.now() - t0) / 1000)}초 · ${j.progress ?? 0}%`;
      if (j.status !== "SUCCEEDED" && j.status !== "FAILED") return;
      clearInterval(regenPollHandle);
      if (j.status === "FAILED") { setBadge("regenBadge", "재생성 실패", "err"); const e = $("regenErr"); if (e) e.textContent = j.errorMessage || ""; return; }
      // 세트가 교체됐다 — 폴더·리포트·상세를 다시 받고 비교 쌍을 "기준 리포트 ↔ 새 세트"로 둔다
      await selectFolder(state.folderId);
      state.pair = { left: sourceReportId, right: null };
      selectReport(sourceReportId);
      setBadge("regenBadge", "재생성 완료", "ok");
    }, 2000);
  }

  /* ---------- 업로드 → 생성 (presign → S3 PUT → complete → POST /api/reviews → 잡 폴링) ---------- */
  const MIME_BY_EXT = { pdf: "application/pdf", md: "text/markdown", markdown: "text/markdown", txt: "text/plain" };
  let genPollHandle = null;
  async function uploadFile(file) {
    // .md 등은 브라우저가 MIME을 비워 보내는 경우가 많다 — 확장자로 보정 (presign/PUT content-type 일치용). e2e.js 와 같은 흐름
    const ext = (file.name.split(".").pop() || "").toLowerCase();
    const contentType = file.type || MIME_BY_EXT[ext] || "application/octet-stream";
    setBadge("genBadge", "presign…", "wait");
    const p = await call("POST", "/api/content/files/presign", { fileName: file.name, contentType, fileSize: file.size });
    if (p.status !== 201 || !p.json?.uploadUrl) { setBadge("genBadge", "presign 실패 " + p.status, "err"); return null; }
    const { contentId, uploadUrl } = p.json;
    setBadge("genBadge", "S3 업로드…", "wait");
    let putStatus = 0, putErr = null;
    const t0 = performance.now();
    try {
      const put = await fetch(uploadUrl, { method: "PUT", headers: { "Content-Type": contentType }, body: file });
      putStatus = put.status;
    } catch (e) { putErr = String(e); }
    api.log({ method: "PUT", path: "(S3 직접) " + uploadUrl.split("?")[0], status: putStatus, ms: Math.round(performance.now() - t0),
      resText: putErr || (putStatus >= 200 && putStatus < 300 ? "(성공 — S3는 본문 없음)" : "(CORS로 응답이 가려졌을 수 있음)") });
    if (putErr || putStatus < 200 || putStatus >= 300) { setBadge("genBadge", "S3 PUT 실패 (버킷 CORS 확인) " + (putStatus || ""), "err"); return null; }
    setBadge("genBadge", "complete…", "wait");
    const c = await call("POST", "/api/content/files/" + encodeURIComponent(contentId) + "/complete", { fileName: file.name });
    if (c.status !== 201 || !c.json?.fileId) { setBadge("genBadge", "complete 실패 " + c.status, "err"); return null; }
    return c.json.fileId;
  }
  $("btnGenerate").onclick = async () => {
    const file = $("file").files[0];
    if (!file) { setBadge("genBadge", "파일을 선택하세요", "err"); return; }
    $("btnGenerate").disabled = true;
    try {
      const fileId = await uploadFile(file);
      if (!fileId) return;
      setBadge("genBadge", "생성 접수 중…", "wait");
      const r = await call("POST", "/api/reviews", { folders: [{ name: null, fileIds: [fileId] }] });
      const job = r.json?.jobs?.[0];
      if (r.status !== 202 || !job?.jobId) { setBadge("genBadge", "생성 접수 실패 " + r.status + " " + errDetail(r), "err"); return; }
      pollGeneration(job.jobId);
    } finally { $("btnGenerate").disabled = !loggedIn(); }
  };
  function pollGeneration(jobId) {
    clearInterval(genPollHandle);
    const t0 = Date.now();
    setBadge("genBadge", "생성 중…", "wait");
    genPollHandle = setInterval(async () => {
      const r = await call("GET", "/api/reviews/jobs/" + encodeURIComponent(jobId), undefined, { quiet: true });
      const j = r.status === 200 ? r.json : { status: "FAILED", errorMessage: "작업 조회 실패 " + r.status };
      $("genTimer").textContent = `경과 ${Math.round((Date.now() - t0) / 1000)}초 · ${j.progress ?? 0}%`;
      if (j.status !== "SUCCEEDED" && j.status !== "FAILED") return;
      clearInterval(genPollHandle);
      if (j.status === "FAILED") { setBadge("genBadge", "생성 실패", "err"); $("genTimer").textContent = j.errorMessage || (j.failedFiles || []).join(", "); return; }
      setBadge("genBadge", "생성 완료", "ok");
      await loadFolders();
      if (j.folderId) selectFolder(j.folderId);
    }, 2000);
  }

  /* ---------- 탭 표시 ---------- */
  document.addEventListener("dev:tab-shown", e => {
    if (e.detail?.tab !== "regen") return;
    mountLogin();
    if (loggedIn()) onLoggedIn();
  });
  renderLogin();
})();
