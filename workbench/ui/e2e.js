/* 문득 개발자 콘솔 — 서버 워크플로우 탭 (구 E2E 하네스 카드 1·1.5·2·3·4·5·6·7·만능 콘솔·로그 이식).
 * 이 IIFE는 #tab-e2e 안의 DOM만 만지고, 토큰·로그·상태는 전부 이 클로저 안에 산다(다른 탭과 공유 0).
 * 로그인 클라이언트 ID는 GET /api/dev/config 의 googleClientId 를 쓴다(하드코딩 없음).
 */
(function () {
  "use strict";
  const section = document.getElementById("tab-e2e");
  const $ = id => section.querySelector("#e2e-" + id);
  const api = window.createApiClient({ storageKey: "dev.e2e.tokens", logEl: $("log") });
  const call = api.call;
  const tokens = () => api.getTokens();
  const loggedIn = () => !!tokens()?.accessToken;

  let config = null;            // /api/dev/config 응답 (첫 표시 때 1회)
  let notionAuthUrl = null, pollHandle = null;
  let pendingSignup = null;     // 428로 끝난 가입 시도의 credential + 서버 약관 버전 (GIS credential은 ~1시간 유효, 저장 안 함)
  let connections = [];         // 마지막 연결 목록 — 추가 감지(개수 비교)·렌더
  let pageItems = [];
  let contents = [];            // 확보한 콘텐츠 {fileId, name, fileType, url}
  let reviewPollHandle = null;
  let folders = [];             // 리뷰 잡에서 나온 folderId
  let exams = [];

  /* ---------- 공용 ---------- */
  function esc(s) { const d = document.createElement("div"); d.textContent = s ?? ""; return d.innerHTML; }
  function pretty(v) { try { return JSON.stringify(typeof v === "string" ? JSON.parse(v) : v, null, 2); } catch (e) { return String(v); } }
  function setBadge(id, text, cls) { const b = $(id); b.textContent = text; b.className = "badge" + (cls ? " " + cls : ""); }
  function setEnabled(ids, on) { ids.forEach(id => { $(id).disabled = !on; }); }
  function preBlock(text) { return `<pre>${esc(pretty(text))}</pre>`; }
  $("btnClearLog").onclick = () => { $("log").innerHTML = '<p class="muted">아직 요청 없음</p>'; };
  $("origin").textContent = location.origin;

  /* ---------- 1단계: 로그인·토큰 ---------- */
  function decodeJwt(t) {
    try { return JSON.parse(atob(t.split(".")[1].replace(/-/g, "+").replace(/_/g, "/"))); } catch (e) { return null; }
  }
  function renderTokens() {
    const li = loggedIn();
    setEnabled(["btnRefresh", "btnLogout", "btnConnList", "btnConnInit", "btnSync", "btnPages",
      "connId", "searchQuery", "btnSearch", "btnToday", "btnExamList", "btnFolderQuizzes", "btnSolveAllGood", "btnSolveAllAgain", "btnReports"], li);
    updateContentButtons(); updateReviewButton(); updateExamButtons();
    if (!li) resetRegenState(); else updateRegenButtons();
    if (!li) { $("tokenInfo").textContent = "로그인 전"; setBadge("s1", "미완료"); setBadge("s15", "대기"); return; }
    const t = tokens();
    const p = decodeJwt(t.accessToken) || {};
    const expLeft = p.exp ? Math.round(p.exp - Date.now() / 1000) : "?";
    $("tokenInfo").textContent =
      `accessToken: ${t.accessToken}\n  · 회원 ID(sub): ${p.sub}\n  · 만료까지: ${expLeft}초\n` +
      `refreshToken: ${t.refreshToken} (회전형 1회용)`;
    setBadge("s1", "로그인됨", "ok");
  }
  function saveTokens(t) { api.setTokens(t); renderTokens(); }
  function clearTokens() { api.clear(); renderTokens(); }

  async function ensureTermsAgreed() {
    if (!loggedIn()) { setBadge("s15", "대기"); $("btnTermsAgree").disabled = true; return; }
    $("btnTermsAgree").disabled = false;
    const st = await call("GET", "/api/members/me/terms");
    if (st.status !== 200) { setBadge("s15", "조회 실패 " + st.status, "err"); return; }
    $("termsVersionInfo").textContent = "서버 현재 버전 v" + st.json?.currentVersion;
    if (st.json?.termsAgreed) { setBadge("s15", `동의됨 · v${st.json?.currentVersion}`, "ok"); return; }
    const ag = await call("POST", "/api/members/me/terms/agree", { termsVersion: st.json?.currentVersion });
    if (ag.status === 200) setBadge("s15", `동의 완료 · v${ag.json?.currentVersion}`, "ok");
    else setBadge("s15", "동의 실패 " + ag.status, "err");
  }

  async function loginWithGoogle(credential, agreedTermsVersion) {
    const body = agreedTermsVersion ? { idToken: credential, agreedTermsVersion } : { idToken: credential };
    const r = await call("POST", "/api/auth/google", body, { auth: false });
    if (r.status === 200 && r.json?.accessToken) {
      pendingSignup = null; $("btnTermsSignup").disabled = true;
      saveTokens({ accessToken: r.json.accessToken, refreshToken: r.json.refreshToken });
      await ensureTermsAgreed(); refreshConnections(); return;
    }
    if (r.status === 428) {
      pendingSignup = { credential, termsVersion: r.json?.currentVersion };
      $("termsVersionInfo").textContent = "서버 현재 버전 v" + r.json?.currentVersion;
      $("btnTermsSignup").disabled = false;
      setBadge("s1", "가입에 약관 동의 필요 (428)", "err");
      setBadge("s15", `가입 대기 · v${r.json?.currentVersion} 동의 필요 — 아래 버튼`, "err");
      return;
    }
    setBadge("s1", "로그인 실패 " + r.status, "err");
  }
  $("btnTermsSignup").onclick = async () => {
    if (!pendingSignup) { setBadge("s15", "재시도할 가입 요청 없음 — 1단계에서 다시 로그인", "err"); return; }
    await loginWithGoogle(pendingSignup.credential, pendingSignup.termsVersion);
  };
  $("btnTermsAgree").onclick = () => ensureTermsAgreed();
  $("btnRefresh").onclick = async () => {
    const r = await call("POST", "/api/auth/refresh", { refreshToken: tokens().refreshToken }, { auth: false });
    if (r.status === 200) saveTokens({ accessToken: r.json.accessToken, refreshToken: r.json.refreshToken });
    else setBadge("s1", "재발급 실패 " + r.status, "err");
  };
  $("btnLogout").onclick = async () => {
    await call("POST", "/api/auth/logout", { refreshToken: tokens().refreshToken });
    clearTokens();
  };
  $("btnClearTok").onclick = clearTokens;

  // 설정은 첫 표시 때 1회 — 이 탭이 보일 때마다 GIS 버튼을 자기 컨테이너에 재마운트한다(auth.js 주석 참고).
  async function mountLogin() {
    if (!config) {
      const r = await call("GET", "/api/dev/config", undefined, { auth: false, quiet: true });
      if (r.status !== 200 || !r.json?.googleClientId) {
        $("gsi").textContent = "설정 조회 실패 " + r.status + " — 게이트(app.dev-api.enabled) 확인";
        return;
      }
      config = r.json;
      // 식별용으로 프로젝트 번호 뒤 5글자만 표시 (예: …kpscr)
      const tail = config.googleClientId.split("-")[1] || config.googleClientId;
      $("clientInfo").textContent = "클라이언트 …" + tail.slice(0, 5) + " (설정에서 수신)";
    }
    window.mountGoogleLogin({ clientId: config.googleClientId, container: $("gsi"),
      onIdToken: credential => loginWithGoogle(credential) });
  }
  document.addEventListener("dev:tab-shown", e => { if (e.detail?.tab === "e2e") mountLogin(); });

  /* ---------- 2단계: 노션 연결 ---------- */
  function selectConnection(id) { $("connId").value = id; renderConnList(); }
  function renderConnList() {
    const selected = $("connId").value.trim();
    $("connList").innerHTML = connections.map(c => {
      const isSelected = c.connectionId === selected;
      return `<div class="tree-root"><div class="tree-row${isSelected ? " selected" : ""}" data-conn="${esc(c.connectionId)}">
        <span>${isSelected ? "✅" : "🗂"}</span>
        <div><div class="title">${esc(c.workspaceName || "(이름 없음)")} <span class="muted">workspace=${esc(c.workspaceId)}</span></div>
          <div class="muted pid">connectionId: ${esc(c.connectionId)}${isSelected ? " — 3단계에 선택됨" : " (클릭해서 선택)"}</div></div>
      </div></div>`;
    }).join("");
    $("connList").querySelectorAll("[data-conn]").forEach(el => { el.onclick = () => selectConnection(el.dataset.conn); });
  }
  // 반환값은 연결 개수 (조회 실패 시 -1) — 인가 폴링이 "개수 변화"로 추가를 감지한다.
  async function refreshConnections(quiet = false) {
    if (!loggedIn()) return -1;
    const r = await call("GET", "/api/connections", undefined, { quiet });
    if (r.status === 200 && Array.isArray(r.json)) {
      connections = r.json; renderConnList();
      if (connections.length > 0) {
        setBadge("s2", `연결됨 · ${connections.length}개 워크스페이스`, "ok");
        $("connInfo").textContent = "연결된 워크스페이스:\n" + pretty(connections);
        return connections.length;
      }
      setBadge("s2", "연결 없음", "wait");
      $("connInfo").textContent = "연결 없음 — [워크스페이스 연결·추가]를 누르세요.";
      return 0;
    }
    setBadge("s2", "조회 실패 " + r.status, "err");
    $("connInfo").textContent = pretty(r.text);
    return -1;
  }
  $("btnConnList").onclick = () => refreshConnections();
  $("btnConnInit").onclick = async () => {
    const r = await call("GET", "/api/connections/notion/authorize-url");
    if (r.status === 200 && r.json?.authorizeUrl) {
      notionAuthUrl = r.json.authorizeUrl;
      $("btnOpenAuth").disabled = false;
      $("connInfo").textContent = "인가 URL 발급 완료 (state 티켓 TTL 5분):\n" + notionAuthUrl
        + "\n\n이미 연결된 워크스페이스가 있다면 인가 화면 상단에서 다른 워크스페이스를 선택하세요 — 추가 연결됩니다.";
    } else setBadge("s2", "인가 URL 발급 실패 " + r.status, "err");
  };
  $("btnOpenAuth").onclick = async () => {
    // 추가 연결도 감지해야 하므로 "존재 여부"가 아니라 "개수 증가"를 본다 (ADR 0011).
    const baseline = await refreshConnections(true);
    window.open(notionAuthUrl, "_blank");
    setBadge("s2", "인가 대기 중…", "wait");
    clearInterval(pollHandle);
    let tries = 0;
    pollHandle = setInterval(async () => {
      if (++tries > 40) {
        clearInterval(pollHandle);
        setBadge("s2", "감지 시간 초과 — 수동 조회하세요 (같은 워크스페이스 재인가는 개수가 안 변합니다)", "err");
        return;
      }
      const count = await refreshConnections(true);
      if (count > Math.max(baseline, 0)) {
        clearInterval(pollHandle);
        api.log({ method: "GET", path: "/api/connections (자동 감지)", status: 200, ms: 0, resText: pretty(connections) });
      }
    }, 3000);
  };

  /* ---------- 3단계: 페이지 목록·검색 ---------- */
  function connQuery(prefix = "?") {
    const id = $("connId").value.trim();
    return id ? prefix + "connectionId=" + encodeURIComponent(id) : "";
  }
  // 동기화·검색은 connectionId가 경로 변수라 생략 불가 — 입력값 → 유일 연결 순으로 해석.
  function resolveConnectionId() {
    const id = $("connId").value.trim();
    if (id) return id;
    return connections.length === 1 ? connections[0].connectionId : null;
  }
  $("btnSync").onclick = async () => {
    const connectionId = resolveConnectionId();
    if (!connectionId) {
      setBadge("sSync", connections.length > 1 ? "워크스페이스가 여러 개 — 2단계 목록에서 선택하세요" : "연결을 먼저 수행하세요 (2단계)", "err");
      return;
    }
    setBadge("sSync", "요청 중…", "wait");
    const r = await call("POST", "/api/connections/" + encodeURIComponent(connectionId) + "/sync");
    if (r.status === 202) { setBadge("sSync", "202 동기화 시작됨", "ok"); fetchPageList(); }
    else if (r.status === 409) {
      setBadge("sSync", "409 " + (r.json?.detail || "충돌"), "err");
      $("pageList").innerHTML = preBlock(r.text) + '<p class="muted">이미 진행 중이면 목록 조회를 눌러 상태를 확인하세요. 이 409 자체가 의도된 에러 계약입니다.</p>';
    } else { setBadge("sSync", "실패 " + r.status, "err"); $("pageList").innerHTML = preBlock(r.text); }
  };
  async function fetchPageList() {
    setBadge("sList", "조회 중…", "wait");
    // 평탄 목록 봉투 — 로컬 필터를 위해 hasNext를 따라 전 페이지를 모은다(한 번에 최대 200건).
    const acc = [];
    let pageNo = 0, r;
    do {
      r = await call("GET", "/api/content/sources/notion/items" + connQuery() + (connQuery() ? "&" : "?") + "page=" + pageNo + "&size=200");
      if (!(r.status === 200 && r.json && Array.isArray(r.json.items))) break;
      acc.push(...r.json.items);
      pageNo++;
    } while (r.json.hasNext);
    if (r.status === 200 && r.json && Array.isArray(r.json.items)) {
      const status = r.json.status;
      pageItems = acc;
      if (status === "COMPLETED") { setBadge("sList", `성공 · ${r.json.totalElements}개`, "ok"); $("pageFilter").disabled = false; renderPageList(); }
      else if (status === "IN_PROGRESS") {
        setBadge("sList", "동기화 진행 중 — 잠시 후 다시 조회", "wait");
        $("pageList").innerHTML = '<p class="muted">서버가 노션에서 목록을 수집하는 중입니다 — 워크스페이스가 크면 1분 가까이 걸립니다. 잠시 후 "목록 조회"를 다시 누르세요.</p>';
      } else if (status === "FAILED") {
        setBadge("sList", "동기화 실패 — 재동기화 필요", "err");
        $("pageList").innerHTML = '<p class="muted">마지막 동기화가 실패했습니다. "동기화 시작"을 다시 눌러 재시도하세요.</p>';
      } else {
        setBadge("sList", "동기화 필요", "err");
        $("pageList").innerHTML = '<p class="muted">아직 동기화한 적이 없습니다(재연결 시에도 리셋됨) — "동기화 시작"을 누르세요.</p>';
      }
    } else if (r.status === 409) {
      pageItems = []; setBadge("sList", "409 연결 필요", "err");
      $("pageList").innerHTML = preBlock(r.text) + '<p class="muted">노션 연결이 없음 — 2단계를 수행하세요. 이 409 자체가 의도된 에러 계약입니다.</p>';
    } else { pageItems = []; setBadge("sList", "실패 " + r.status, "err"); $("pageList").innerHTML = preBlock(r.text); }
  }
  $("btnPages").onclick = fetchPageList;
  $("pageFilter").oninput = renderPageList;
  function pageRow(p, cls, icon) {
    return `<div class="tree-root"><div class="tree-row ${cls}" data-id="${esc(p.id)}">
      <span class="tree-toggle">·</span><span>${icon}</span>
      <div><div class="title">${esc(p.title) || "(제목 없음)"}</div><div class="muted pid">${esc(p.id)}</div></div>
    </div></div>`;
  }
  function bindPageRows(container, cls) {
    container.querySelectorAll("." + cls).forEach(el => { el.onclick = () => {
      $("pageInput").value = el.dataset.id;
      $("pageInput").dispatchEvent(new Event("input"));
      $("pageInput").scrollIntoView({ behavior: "smooth", block: "center" });
    }; });
  }
  function renderPageList() {
    const f = $("pageFilter").value.trim().toLowerCase();
    const shown = pageItems.filter(p => !f || (p.title || "").toLowerCase().includes(f));
    $("pageCount").textContent = pageItems.length ? `${shown.length}/${pageItems.length}개 표시` : "";
    if (pageItems.length === 0) {
      $("pageList").innerHTML = '<p class="muted">동기화는 완료됐지만 페이지가 없습니다 — 연결 시 공유한 페이지만 보입니다. 페이지를 추가로 공유하려면 재연결 후 재동기화하세요.</p>';
      return;
    }
    $("pageList").innerHTML = shown.map(p => pageRow(p, "page-item", "📄")).join("");
    bindPageRows($("pageList"), "page-item");
  }
  async function runSearch() {
    const q = $("searchQuery").value.trim();
    if (!q) { setBadge("searchBadge", "검색어를 입력하세요", "err"); return; }
    const connectionId = resolveConnectionId();
    if (!connectionId) { setBadge("searchBadge", "연결을 먼저 선택하세요 (2단계)", "err"); return; }
    setBadge("searchBadge", "검색 중…", "wait");
    const r = await call("GET", "/api/connections/" + encodeURIComponent(connectionId) + "/pages/search?query=" + encodeURIComponent(q));
    if (r.status === 200 && Array.isArray(r.json?.pages)) {
      setBadge("searchBadge", `성공 · ${r.json.pages.length}건`, "ok");
      $("searchList").innerHTML = r.json.pages.length
        ? r.json.pages.map(p => pageRow(p, "search-item", p.icon ? esc(p.icon) : "📄")).join("")
        : '<p class="muted">매칭된 페이지 없음 — 연결 시 공유한 페이지 안에서만 검색됩니다.</p>';
      bindPageRows($("searchList"), "search-item");
    } else if (r.status === 409) {
      setBadge("searchBadge", "409 연결 필요", "err");
      $("searchList").innerHTML = preBlock(r.text) + '<p class="muted">노션 연결이 없거나 폐기됨 — 2단계를 수행하세요.</p>';
    } else { setBadge("searchBadge", "실패 " + r.status, "err"); $("searchList").innerHTML = preBlock(r.text); }
  }
  $("btnSearch").onclick = runSearch;
  $("searchQuery").onkeydown = e => { if (e.key === "Enter") runSearch(); };

  /* ---------- 4단계: 콘텐츠 확보 (fileId) ---------- */
  function extractPageId(s) {
    const m = (s || "").replace(/-/g, "").match(/[0-9a-f]{32}/i);
    return m ? m[0].replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, "$1-$2-$3-$4-$5").toLowerCase() : null;
  }
  function updateContentButtons() {
    const li = loggedIn();
    $("btnNotionContent").disabled = !(li && extractPageId($("pageInput").value));
    $("btnUpload").disabled = !(li && $("fileInput").files.length);
  }
  $("pageInput").oninput = () => {
    $("pageId").textContent = extractPageId($("pageInput").value) || "- (32자리 16진수 ID를 찾지 못함)";
    updateContentButtons();
  };
  $("fileInput").onchange = updateContentButtons;
  function addContent(c) {
    contents.push(c);
    renderContents();
    $("fileIdsInput").value = contents.map(x => x.fileId).join(", ");   // 5단계 입력 자동 축적
    updateReviewButton();
  }
  function renderContents() {
    if (!contents.length) { $("contentList").innerHTML = '<p class="muted">아직 확보된 콘텐츠 없음</p>'; return; }
    $("contentList").innerHTML = contents.map(c => `
      <div class="q"><span class="qtype">${esc(c.fileType)}</span> <strong>${esc(c.name)}</strong>
        <div class="muted">fileId: <code>${esc(c.fileId)}</code>${c.url ? ` · url: ${esc(c.url)}` : ""}</div></div>`).join("");
  }
  $("btnNotionContent").onclick = async () => {
    const notionPageId = extractPageId($("pageInput").value);
    if (!notionPageId) { setBadge("s4", "노션 페이지 ID를 찾지 못함", "err"); return; }
    const connectionId = resolveConnectionId();   // 비면 서버가 단일 연결을 자동 해석
    setBadge("s4", "콘텐츠 생성 중…", "wait");
    const r = await call("POST", "/api/content/notion", { connectionId, notionPageId });
    if (r.status === 201 && r.json?.fileId) { setBadge("s4", "콘텐츠 생성됨", "ok"); addContent(r.json); }
    else { setBadge("s4", "실패 " + r.status, "err"); $("contentList").innerHTML = preBlock(r.text) + $("contentList").innerHTML; }
  };
  const MIME_BY_EXT = {
    pdf: "application/pdf", md: "text/markdown", markdown: "text/markdown", txt: "text/plain",
    doc: "application/msword",
    docx: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    ppt: "application/vnd.ms-powerpoint",
    pptx: "application/vnd.openxmlformats-officedocument.presentationml.presentation",
  };
  $("btnUpload").onclick = async () => {
    const file = $("fileInput").files[0];
    if (!file) { setBadge("uploadBadge", "파일을 선택하세요", "err"); return; }
    // .md 등은 브라우저가 MIME을 비워 보내는 경우가 많다 — 확장자로 보정 (presign/PUT content-type 일치용).
    const ext = (file.name.split(".").pop() || "").toLowerCase();
    const contentType = file.type || MIME_BY_EXT[ext] || "application/octet-stream";
    setBadge("uploadBadge", "presign 요청 중…", "wait");
    const p = await call("POST", "/api/content/files/presign", { fileName: file.name, contentType, fileSize: file.size });
    if (p.status !== 201 || !p.json?.uploadUrl) { setBadge("uploadBadge", "presign 실패 " + p.status, "err"); return; }
    const { contentId, uploadUrl } = p.json;
    setBadge("uploadBadge", "S3 업로드 중…", "wait");
    let putStatus = 0, putErr = null;
    const t0 = performance.now();
    try {
      const put = await fetch(uploadUrl, { method: "PUT", headers: { "Content-Type": contentType }, body: file });
      putStatus = put.status;
    } catch (e) { putErr = String(e); }
    api.log({ method: "PUT", path: "(S3 직접) " + uploadUrl.split("?")[0], status: putStatus, ms: Math.round(performance.now() - t0),
      resText: putErr || (putStatus >= 200 && putStatus < 300 ? "(성공 — S3는 본문 없음)" : "(CORS로 응답이 가려졌을 수 있음)") });
    if (putErr || putStatus < 200 || putStatus >= 300) { setBadge("uploadBadge", "S3 PUT 실패 (버킷 CORS 확인) " + (putStatus || ""), "err"); return; }
    setBadge("uploadBadge", "complete 요청 중…", "wait");
    const c = await call("POST", "/api/content/files/" + encodeURIComponent(contentId) + "/complete", { fileName: file.name });
    if (c.status === 201 && c.json?.fileId) { setBadge("uploadBadge", "업로드 완료", "ok"); addContent(c.json); }
    else setBadge("uploadBadge", "complete 실패 " + c.status, "err");
  };

  /* ---------- 5단계: 리뷰 생성 (비동기 잡 + 폴링) ---------- */
  function updateReviewButton() { $("btnGenReview").disabled = !(loggedIn() && $("fileIdsInput").value.trim()); }
  $("fileIdsInput").oninput = updateReviewButton;
  $("btnGenReview").onclick = async () => {
    const fileIds = $("fileIdsInput").value.split(",").map(s => s.trim()).filter(Boolean);
    if (!fileIds.length) { setBadge("s5", "fileId를 입력하세요", "err"); return; }
    setBadge("s5", "작업 접수 중…", "wait");
    const name = $("folderNameInput").value.trim() || null;
    const r = await call("POST", "/api/reviews", { folders: [{ name, fileIds }] });
    if (r.status === 202 && Array.isArray(r.json?.jobs) && r.json.jobs.length > 0) {
      setBadge("s5", `202 접수됨 · ${r.json.jobs.length}개 잡`, "wait");
      pollReviewJobs(r.json.jobs);
    } else { setBadge("s5", "실패 " + r.status, "err"); $("reviewResult").innerHTML = preBlock(r.text); }
  };
  function renderReviewJobs(jobs, o = REVIEW_POLL) {
    $(o.result).innerHTML = jobs.map(j => `
      <div class="q"><span class="qtype">${esc(j.status)}</span> <strong>job</strong> <code>${esc(j.jobId)}</code>
        <div class="muted">폴더: ${esc(j.folderName ?? "-")} · 진척도 ${j.progress ?? 0}%</div>
        ${j.folderId ? `<div class="ans">생성된 폴더 ID: ${esc(j.folderId)}</div>` : ""}
        ${Array.isArray(j.failedFiles) && j.failedFiles.length ? `<div class="err">생성 실패 파일: ${esc(j.failedFiles.join(", "))}</div>` : ""}
        ${j.errorMessage ? `<div class="err">오류: ${esc(j.errorMessage)}</div>` : ""}
      </div>`).join("");
  }
  const REVIEW_POLL = { badge: "s5", result: "reviewResult", timer: "reviewTimer", regen: false };
  const REGEN_POLL = { badge: "s65", result: "regenJobResult", timer: "regenTimer", regen: true };
  function pollReviewJobs(started, o = REVIEW_POLL) {
    clearInterval(reviewPollHandle);
    const jobs = started.map(j => ({ ...j, progress: 0 }));
    renderReviewJobs(jobs, o);
    const t0 = Date.now();
    reviewPollHandle = setInterval(async () => {
      let done = true;
      for (const j of jobs) {
        if (j.status === "SUCCEEDED" || j.status === "FAILED") continue;
        const r = await call("GET", "/api/reviews/jobs/" + encodeURIComponent(j.jobId), undefined, { quiet: true });
        if (r.status === 200 && r.json) Object.assign(j, r.json);
        else { j.status = "FAILED"; j.errorMessage = "작업 조회 실패 " + r.status; }
        if (j.status !== "SUCCEEDED" && j.status !== "FAILED") done = false;
      }
      $(o.timer).textContent = `경과 ${Math.round((Date.now() - t0) / 1000)}초 (텍스트 추출 + LLM 생성, 수십 초 걸릴 수 있음)`;
      renderReviewJobs(jobs, o);
      if (done) {
        clearInterval(reviewPollHandle);
        const ok = jobs.filter(j => j.status === "SUCCEEDED");
        setBadge(o.badge, ok.length === jobs.length ? `성공 · ${ok.length}개 완료` : `완료 · 성공 ${ok.length}/${jobs.length}`, ok.length === jobs.length ? "ok" : "err");
        $(o.timer).textContent = `완료: ${Math.round((Date.now() - t0) / 1000)}초`;
        if (o.regen) { onRegenDone(jobs[0]); return; }
        addFolders(ok.map(j => j.folderId).filter(Boolean));   // 7단계 입력에 folderId 축적
      }
    }, 2000);
  }

  /* ---------- 6단계: 오늘의 복습 ---------- */
  const GRADES = ["AGAIN", "HARD", "GOOD", "EASY"];
  $("btnToday").onclick = async () => {
    setBadge("s6", "조회 중…", "wait");
    const r = await call("GET", "/api/reviews/today");
    if (r.status === 200 && Array.isArray(r.json?.quizzes)) { setBadge("s6", `성공 · ${r.json.quizzes.length}개`, "ok"); renderToday(r.json.quizzes); }
    else { setBadge("s6", "실패 " + r.status, "err"); $("todayList").innerHTML = preBlock(r.text); }
  };
  function renderToday(quizzes) {
    if (!quizzes.length) { $("todayList").innerHTML = '<p class="muted">오늘 복습할 퀴즈가 없습니다.</p>'; return; }
    $("todayList").innerHTML = quizzes.map(q => `
      <div class="q" data-quiz="${esc(q.quizId)}"><strong>${esc(q.question)}</strong>
        <div class="ans">정답: ${esc(q.answer)}</div>
        <div class="muted">quizId: ${esc(q.quizId)} · dueAt: ${esc(q.dueAt)}</div>
        <div class="row">${GRADES.map(g => `<button data-grade="${g}">${g}</button>`).join("")}<span class="badge grade-badge">대기</span></div>
      </div>`).join("");
    $("todayList").querySelectorAll(".q").forEach(card => {
      const quizId = card.dataset.quiz, badge = card.querySelector(".grade-badge");
      card.querySelectorAll("[data-grade]").forEach(btn => { btn.onclick = async () => {
        badge.textContent = "전송 중…"; badge.className = "badge grade-badge wait";
        const r = await call("POST", "/api/reviews/cards/" + encodeURIComponent(quizId) + "/complete", { grade: btn.dataset.grade });
        if (r.status === 204) { badge.textContent = btn.dataset.grade + " 완료"; badge.className = "badge grade-badge ok"; }
        else { badge.textContent = "실패 " + r.status; badge.className = "badge grade-badge err"; }
      }; });
    });
  }

  /* ---------- 6.5단계: 회독 풀이·리포트·재생성 (DEV-634) ---------- */
  let regenQuizzes = [];        // 마지막으로 조회한 폴더 퀴즈
  let regenReportId = null;     // 상세로 연 리포트
  let regenDetail = null;
  const regenFolder = () => $("regenFolderId").value.trim();
  function updateRegenButtons() {
    const li = loggedIn();
    setEnabled(["btnFolderQuizzes", "btnSolveAllGood", "btnSolveAllAgain", "btnReports"], li && !!regenFolder());
    const r = regenDetail && regenDetail.regenerate;
    $("btnRegenerate").disabled = !(li && regenReportId && (r === "PREMIUM" || r === "FREE_TRIAL"));
    $("btnFreeTrial").disabled = !(li && regenReportId && regenDetail && regenDetail.trialAvailable);
  }
  function resetRegenState() {
    regenQuizzes = []; regenReportId = null; regenDetail = null;
    $("regenQuizList").innerHTML = ""; $("regenReportList").innerHTML = ""; $("regenReportDetail").innerHTML = "";
    updateRegenButtons();
  }
  $("regenFolderId").oninput = resetRegenState;
  function errCode(r) { return r.json?.code || r.json?.detail || r.text || ""; }
  function attemptLabel(r) { return r.status === 204 ? "204 기록됨" : `${r.status} ${errCode(r)}`; }
  function attemptBody(q, choice) {
    return choice == null ? { grade: "AGAIN", selectedChoice: null, source: "APP" }
      : { grade: choice === q.answer ? "GOOD" : "AGAIN", selectedChoice: choice, source: "APP" };
  }
  function postAttempt(q, choice) {
    return call("POST", "/api/reviews/cards/" + encodeURIComponent(q.quizId) + "/attempt", attemptBody(q, choice));
  }
  async function loadRegenQuizzes() {
    setBadge("s65", "퀴즈 조회 중…", "wait");
    const r = await call("GET", "/api/quiz-folders/" + encodeURIComponent(regenFolder()) + "/quizzes");
    if (r.status === 200 && Array.isArray(r.json?.quizzes)) {
      regenQuizzes = r.json.quizzes;
      setBadge("s65", `퀴즈 ${regenQuizzes.length}개 · ${r.json.name ?? ""}`, "ok");
      renderRegenQuizzes();
      return true;
    }
    setBadge("s65", "퀴즈 조회 실패 " + r.status + " " + errCode(r), "err");
    $("regenQuizList").innerHTML = preBlock(r.text);
    return false;
  }
  function renderRegenQuizzes() {
    if (!regenQuizzes.length) { $("regenQuizList").innerHTML = '<p class="muted">퀴즈 없음</p>'; return; }
    $("regenQuizList").innerHTML = regenQuizzes.map((q, i) => `
      <div class="q" data-i="${i}"><strong>${esc(q.question)}</strong>
        <div class="ans">정답: ${esc(q.answer)}</div>
        <div class="muted">quizId: ${esc(q.quizId)}${q.active === false ? " · 비활성" : ""}</div>
        <div class="row">${(q.choices || []).map((c, k) => `<button data-c="${k}">${esc(c)}</button>`).join("")}
          <button data-c="-1">모르겠어요</button><span class="badge attempt-badge">대기</span></div>
      </div>`).join("");
    $("regenQuizList").querySelectorAll(".q").forEach(card => {
      const q = regenQuizzes[Number(card.dataset.i)], badge = card.querySelector(".attempt-badge");
      card.querySelectorAll("[data-c]").forEach(btn => { btn.onclick = async () => {
        const k = Number(btn.dataset.c), choice = k < 0 ? null : q.choices[k];
        badge.textContent = "전송 중…"; badge.className = "badge attempt-badge wait";
        const r = await postAttempt(q, choice);
        badge.textContent = attemptLabel(r); badge.className = "badge attempt-badge " + (r.status === 204 ? "ok" : "err");
      }; });
    });
  }
  $("btnFolderQuizzes").onclick = loadRegenQuizzes;
  async function solveAll(good) {
    if (!(await loadRegenQuizzes())) return;   // 항상 최신 목록(폴더 변경·재생성 후 옛 quizId 방지)
    let okCount = 0, fail = null;
    const cards = $("regenQuizList").querySelectorAll(".q");
    for (let i = 0; i < regenQuizzes.length; i++) {
      const q = regenQuizzes[i], badge = cards[i]?.querySelector(".attempt-badge");
      const choice = good ? q.answer : ((q.choices || []).find(c => c !== q.answer) ?? null);
      setBadge("s65", `풀이 중 ${i + 1}/${regenQuizzes.length}`, "wait");
      const r = await postAttempt(q, choice);
      if (badge) { badge.textContent = attemptLabel(r); badge.className = "badge attempt-badge " + (r.status === 204 ? "ok" : "err"); }
      if (r.status === 204) okCount++; else if (!fail) fail = `${r.status} ${errCode(r)}`;
    }
    setBadge("s65", `풀이 ${okCount}/${regenQuizzes.length} 기록` + (fail ? ` · 첫 실패 ${fail}` : " · 리포트 목록을 조회하세요"),
      fail ? "err" : "ok");
  }
  $("btnSolveAllGood").onclick = () => solveAll(true);
  $("btnSolveAllAgain").onclick = () => solveAll(false);
  $("btnReports").onclick = async () => {
    setBadge("s65", "리포트 조회 중…", "wait");
    const r = await call("GET", "/api/reviews/reports?folderId=" + encodeURIComponent(regenFolder()));
    if (r.status === 200 && Array.isArray(r.json?.reports)) {
      setBadge("s65", `리포트 ${r.json.reports.length}개`, "ok");
      renderRegenReports(r.json.reports);
    } else { setBadge("s65", "리포트 조회 실패 " + r.status + " " + errCode(r), "err"); $("regenReportList").innerHTML = preBlock(r.text); }
  };
  function renderRegenReports(reports) {
    if (!reports.length) { $("regenReportList").innerHTML = '<p class="muted">리포트 없음 (한 바퀴를 모두 풀어야 생성됩니다)</p>'; return; }
    $("regenReportList").innerHTML = reports.map(rp => `
      <div class="tree-root"><div class="tree-row regen-report" data-id="${esc(rp.reportId)}">
        <span class="tree-toggle">·</span><span>📋</span>
        <div><div class="title">${esc(rp.cycleNo)}회독 · ${esc(rp.correctCount)}/${esc(rp.totalCount)} 정답</div>
          <div class="muted pid">${esc(rp.reportId)} · 완료 ${esc(rp.completedAt)} · ${esc(rp.folderName ?? "")}</div></div>
      </div></div>`).join("");
    $("regenReportList").querySelectorAll(".regen-report").forEach(el => { el.onclick = () => openRegenReport(el.dataset.id); });
  }
  async function openRegenReport(reportId) {
    setBadge("s65", "리포트 상세 조회 중…", "wait");
    const r = await call("GET", "/api/reviews/reports/" + encodeURIComponent(reportId));
    if (r.status !== 200 || !r.json) {
      setBadge("s65", "리포트 상세 실패 " + r.status + " " + errCode(r), "err");
      $("regenReportDetail").innerHTML = preBlock(r.text); return;
    }
    regenReportId = reportId; regenDetail = r.json;
    const d = r.json;
    setBadge("s65", `리포트 ${reportId} · regenerate=${d.regenerate}`, "ok");
    $("regenReportDetail").innerHTML = `
      <div class="q"><strong>리포트 상세</strong> <code>${esc(reportId)}</code>
        <div class="muted">access: ${esc(d.access)} · regenerate: <strong>${esc(d.regenerate)}</strong> ·
          regenerationJobId: ${esc(d.regenerationJobId ?? "null")} · trialAvailable: ${esc(d.trialAvailable)}</div>
        <div class="muted">정답 ${esc(d.correctCount)} / ${esc(d.totalCount)}</div>
        ${(d.quizResults || []).map(x => `<div class="${x.correct ? "ans" : "err"}">${x.correct ? "O" : "X"} ${esc(x.question)}
          <span class="muted">(선택: ${esc(x.selectedChoice ?? "모르겠어요")})</span></div>`).join("")}
        <details><summary>원문 JSON</summary>${preBlock(r.text)}</details>
      </div>`;
    updateRegenButtons();
  }
  $("btnFreeTrial").onclick = async () => {
    if (!regenReportId) return;
    setBadge("s65", "무료 체험 해제 중…", "wait");
    const r = await call("POST", "/api/reviews/reports/" + encodeURIComponent(regenReportId) + "/free-trial");
    if (r.status === 200) { setBadge("s65", "무료 체험 적용됨 (200)", "ok"); await openRegenReport(regenReportId); }
    else { setBadge("s65", "무료 체험 실패 " + r.status + " " + errCode(r), "err"); $("regenJobResult").innerHTML = preBlock(r.text); }
  };
  $("btnRegenerate").onclick = async () => {
    if (!regenReportId) return;
    setBadge("s65", "재생성 접수 중…", "wait");
    const r = await call("POST", "/api/reviews/reports/" + encodeURIComponent(regenReportId) + "/regenerate");
    if (r.status === 202 && r.json?.jobId) {
      setBadge("s65", "202 접수됨 · 폴링 중", "wait");
      pollReviewJobs([{ jobId: r.json.jobId, folderName: r.json.folderId }], REGEN_POLL);
    } else {
      // 4xx 는 ProblemDetail code(REPORT_NOT_LATEST 등)를 그대로 보여 에러 계약을 확인한다.
      setBadge("s65", `실패 ${r.status} ${r.json?.code ?? ""}`, "err");
      $("regenJobResult").innerHTML = preBlock(r.text);
    }
  };
  async function onRegenDone(job) {
    if (job?.status !== "SUCCEEDED") {
      setBadge("s65", `재생성 실패 ${job?.failureCode ?? ""} ${job?.errorMessage ?? ""}`.trim(), "err");
      updateRegenButtons(); return;
    }
    // 새 세트와 regenerate=UNAVAILABLE 을 다시 불러 보여 준다.
    if (job.folderId) $("regenFolderId").value = job.folderId;
    await loadRegenQuizzes();
    if (regenReportId) await openRegenReport(regenReportId);
  }

  /* ---------- 7단계: 시험 ---------- */
  function addFolders(ids) {
    ids.forEach(id => { if (!folders.includes(id)) folders.push(id); });
    if (folders.length) $("folderIdsInput").value = folders.join(", ");
    if (folders.length && !$("regenFolderId").value.trim()) $("regenFolderId").value = folders[0];
    updateExamButtons(); updateRegenButtons();
  }
  function updateExamButtons() {
    const li = loggedIn();
    $("btnExamCreate").disabled = !(li && $("folderIdsInput").value.trim());
    setEnabled(["btnExamGet", "btnExamComplete", "btnExamResult", "btnExamRestart", "btnExamDelete"], li && $("examIdInput").value.trim());
  }
  $("folderIdsInput").oninput = updateExamButtons;
  $("examIdInput").oninput = updateExamButtons;
  const examId = () => encodeURIComponent($("examIdInput").value.trim());
  $("btnExamCreate").onclick = async () => {
    const folderIds = $("folderIdsInput").value.split(",").map(s => s.trim()).filter(Boolean);
    if (!folderIds.length) { setBadge("s7", "folderId를 입력하세요", "err"); return; }
    setBadge("s7", "시험 생성 중…", "wait");
    const r = await call("POST", "/api/exams", { folderIds });
    if (r.status === 201 && r.json?.id) { setBadge("s7", "201 생성됨", "ok"); $("examIdInput").value = r.json.id; updateExamButtons(); renderExamSession(r.json); }
    else { setBadge("s7", "실패 " + r.status, "err"); $("examSession").innerHTML = preBlock(r.text); }
  };
  $("btnExamList").onclick = async () => {
    const r = await call("GET", "/api/exams");
    if (r.status === 200 && Array.isArray(r.json)) { exams = r.json; renderExamSummaries(); }
    else $("examSummaries").innerHTML = preBlock(r.text);
  };
  $("btnExamGet").onclick = async () => {
    const r = await call("GET", "/api/exams/" + examId());
    if (r.status === 200 && r.json?.id) { setBadge("s7", "세션 조회됨", "ok"); $("examResult").innerHTML = ""; renderExamSession(r.json); }
    else { setBadge("s7", "실패 " + r.status, "err"); $("examSession").innerHTML = preBlock(r.text); }
  };
  $("btnExamComplete").onclick = async () => {
    const r = await call("POST", "/api/exams/" + examId() + "/complete");
    if (r.status === 200 && r.json) { setBadge("s7", "채점 완료", "ok"); renderExamResult(r.json); }
    else { setBadge("s7", "실패 " + r.status, "err"); $("examResult").innerHTML = preBlock(r.text); }
  };
  $("btnExamResult").onclick = async () => {
    const r = await call("GET", "/api/exams/" + examId() + "/result");
    if (r.status === 200 && r.json) renderExamResult(r.json); else $("examResult").innerHTML = preBlock(r.text);
  };
  $("btnExamRestart").onclick = async () => {
    const r = await call("POST", "/api/exams/" + examId() + "/restart");
    if (r.status === 200 && r.json?.id) { setBadge("s7", "재시작됨", "ok"); $("examResult").innerHTML = ""; renderExamSession(r.json); }
    else { setBadge("s7", "실패 " + r.status, "err"); $("examSession").innerHTML = preBlock(r.text); }
  };
  $("btnExamDelete").onclick = async () => {
    const r = await call("DELETE", "/api/exams/" + examId());
    if (r.status === 204) { setBadge("s7", "삭제됨 (204)", "ok"); $("examSession").innerHTML = ""; $("examResult").innerHTML = ""; }
    else setBadge("s7", "실패 " + r.status, "err");
  };
  function renderExamSummaries() {
    if (!exams.length) { $("examSummaries").innerHTML = '<p class="muted">시험 없음</p>'; return; }
    $("examSummaries").innerHTML = exams.map(e => `
      <div class="tree-root"><div class="tree-row exam-item" data-id="${esc(e.id)}">
        <span class="tree-toggle">·</span><span>📝</span>
        <div><div class="title">${esc(e.name)}</div>
          <div class="muted pid">${esc(e.id)} · ${esc(e.status)} · 응답 ${e.answeredCount}/${e.totalCount} · 폴더 ${e.folderCount}</div></div>
      </div></div>`).join("");
    $("examSummaries").querySelectorAll(".exam-item").forEach(el => { el.onclick = () => {
      $("examIdInput").value = el.dataset.id; updateExamButtons();
      $("examIdInput").scrollIntoView({ behavior: "smooth", block: "center" });
    }; });
  }
  function renderExamSession(s) {
    const questions = s.questions || [];
    $("examSession").innerHTML =
      `<p class="muted">examId: <code>${esc(s.id)}</code> · ${esc(s.name)} · 응답 ${s.answeredCount}/${questions.length}</p>` +
      questions.map((q, i) => `
        <div class="q" data-quiz="${esc(q.id)}"><strong>Q${i + 1}.</strong> ${esc(q.question)}
          ${q.sourceRef ? `<div class="muted">source: ${esc(q.sourceRef)}</div>` : ""}
          <div class="choices">${(q.choices || []).map(c =>
            `<label class="inline"><input type="radio" name="e2e-exq-${esc(q.id)}" value="${esc(c)}"> ${esc(c)}</label>`).join("")}</div>
          <span class="badge ans-badge">미응답</span>
        </div>`).join("");
    $("examSession").querySelectorAll(".q").forEach(card => {
      const quizId = card.dataset.quiz, badge = card.querySelector(".ans-badge");
      card.querySelectorAll("input[type=radio]").forEach(radio => { radio.onchange = async () => {
        badge.textContent = "제출 중…"; badge.className = "badge ans-badge wait";
        const r = await call("PATCH", "/api/exams/" + encodeURIComponent(s.id) + "/answers", { quizId, selectedChoice: radio.value });
        if (r.status === 204) { badge.textContent = "제출됨"; badge.className = "badge ans-badge ok"; }
        else { badge.textContent = "실패 " + r.status; badge.className = "badge ans-badge err"; }
      }; });
    });
  }
  function renderExamResult(res) {
    $("examResult").innerHTML = `
      <div class="q"><strong>${esc(res.name)}</strong> 결과 · examId <code>${esc(res.examId)}</code>
        <div class="muted">총 ${res.totalCount} · 응답 ${res.answeredCount} ·
          정답 <span style="color:var(--ok)">${res.correctCount}</span> · 오답 <span style="color:var(--bad)">${res.incorrectCount}</span></div>
      </div>`;
  }

  /* ---------- 만능 요청 콘솔 ---------- */
  $("btnRaw").onclick = async () => {
    const method = $("rawMethod").value, path = $("rawPath").value.trim();
    if (!path) { alert("경로를 입력하세요 (예: /api/exams)"); return; }
    const raw = $("rawBody").value.trim();
    let body;
    if (raw) { try { body = JSON.parse(raw); } catch (e) { alert("본문 JSON 파싱 실패: " + e); return; } }
    await call(method, path, body, { auth: $("rawAuth").checked });
  };

  /* ---------- 초기화 ---------- */
  (async function init() {
    const r = await call("GET", "/api/connections", undefined, { quiet: true, auth: false });
    if (r.status === 401) setBadge("health", "정상 (401 응답)", "ok");
    else if (r.status === 0) setBadge("health", "API 서버 응답 없음", "err");
    else setBadge("health", "응답 " + r.status, r.status < 500 ? "ok" : "err");
    renderTokens();
    if (loggedIn()) ensureTermsAgreed().then(() => refreshConnections(true)).catch(e => setBadge("s15", "오류 " + e, "err"));
  })();
})();
