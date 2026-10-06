/* 문득 개발자 콘솔 — 퀴즈 생성 테스트 탭 (구 /workbench/index.html 이식 — 청킹 파이프라인 비교, DEV-442 · 실행 슬롯·채점 DEV-417).
 * 이 IIFE는 #tab-workbench 안의 DOM만 만지고, 로그인·토큰·설정·실행 결과·폴링 타이머는 전부 이 클로저 안에 산다(다른 탭과 공유 0). 요청/응답 로그 패널은 두지 않는다(logEl 없음 → api.js log()가 no-op).
 *
 * 경로: GET /api/dev/config · GET /api/dev/workbench/files?fileType=MD|TXT|PDF|PPT|PPTX(형식별 호출 후 합침) · POST /api/dev/workbench/runs
 *       · 소스 준비(앱 API): POST /api/content/files/presign·/{contentId}/complete · GET /api/connections(/notion/authorize-url)
 *         · POST /api/connections/{id}/sync · GET /api/content/sources/notion/items · POST /api/content/notion
 *       · GET /api/dev/workbench/runs/{runId}(RUNNING 동안 2초 폴링) · PUT …/runs/{runId}/grades · POST …/runs/{runId}/costs
 * 실행 단위는 슬롯(파이프라인 + 옵션, 최대 4개) — 같은 파이프라인을 다른 옵션으로 여러 번 넣을 수 있고 전부 병렬로 돈다.
 * 요청 body: { fileId, summaryModelId, generationModelId, totalBudget?, split?, slots: [{pipeline, options}] }
 * api(): createApiClient.call(절대 throw 안 함) 위에 구 페이지 의미를 얹는다 —
 *        non-2xx는 throw, 401은 자동 로그아웃, 403 TERMS_NOT_AGREED는 약관 동의 후 1회 재시도.
 * localStorage: dev.workbench.tokens({accessToken, refreshToken})
 *               · dev.workbench.slots · dev.workbench.split · dev.workbench.budget
 */
(function () {
  "use strict";
  const section = document.getElementById("tab-workbench");
  const $ = id => section.querySelector("#wb-" + id);
  const client = window.createApiClient({ storageKey: "dev.workbench.tokens", logEl: null });
  const loggedIn = () => !!client.getTokens()?.accessToken;
  const PREF = { slots: "dev.workbench.slots",
                 split: "dev.workbench.split", budget: "dev.workbench.budget" };

  let config = null;   // /api/dev/config 응답 (첫 표시 때 1회)
  let run = null;      // 마지막 실행 결과 (폴링·costs·grades로 갱신)
  let timer = null;    // 폴링 타이머

  const COLORS = { baseline: "var(--p-baseline)", semantic: "var(--p-semantic)", cluster: "var(--p-cluster)" };
  const colorOf = id => COLORS[id] || "var(--p-other)";
  const dot = id => `<span class="dot" style="background:${colorOf(id)}"></span>`;

  /* ---------- 공용 ---------- */
  function esc(s) { return String(s ?? "").replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]); }
  function num(v) { return v == null ? "–" : Number(v).toFixed(3); }
  function setBadge(id, text, cls) { const b = $(id); b.textContent = text; b.className = "badge" + (cls ? " " + cls : ""); }
  function showErr(id, msg) { const el = $(id); el.textContent = msg || ""; el.hidden = !msg; }
  function pref(key) { try { return localStorage.getItem(key); } catch (e) { return null; } }
  function setPref(key, v) { try { localStorage.setItem(key, v); } catch (e) { /* 저장 불가 환경 — 무시 */ } }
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
    $("sources").hidden = !li;
    if (!li) { $("status").hidden = true; $("compare").hidden = true; clearInterval(authPoll); }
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
  // 옵션 key는 슬롯 options[key]로 그대로 서버에 전달된다 (type: number | bool | select | model).
  // model: 호출 역할별 모델 — 후보는 /api/dev/config 의 모델 목록(source: summary | generation | transcribe | any=생성+요약 합집합), 비우면 서버 기본 모델
  // (생성: 운영 생성 모델, 요약: default-summary-model, 변환: 서버 PDF_TRANSCRIBE_MODEL_ID, 중요도·개념: 그 슬롯의 생성 모델).
  // 중요도·개념 추출은 보조 호출이라 요약용 저가 모델도 고를 수 있게 합집합을 쓴다. 변환 옵션은 pdf·ppt·pptx 파일을 골랐을 때만 보인다.
  const MODEL_OPTS = {
    transcribe: { key: "transcribeModelId", label: "텍스트 변환 모델", type: "model", source: "transcribe", hint: "같은 모델 슬롯끼리 청크 공유" },
    generation: { key: "generationModelId", label: "생성 모델", type: "model", source: "generation" },
    summary: { key: "summaryModelId", label: "요약 모델", type: "model", source: "summary" },
    importance: { key: "importanceModelId", label: "중요도 모델", type: "model", source: "any", hint: "기본: 생성 모델" },
    concept: { key: "conceptModelId", label: "개념 추출 모델", type: "model", source: "any", hint: "기본: 생성 모델" },
  };
  const PIPELINE_SPECS = {
    baseline: {
      desc: "문서 통째로 1회 생성(프로덕션 v4 + 예산 문항 수 지시). 요약 모델 미사용",
      opts: [MODEL_OPTS.transcribe, MODEL_OPTS.generation] },
    semantic: {
      desc: "인접 청크 임베딩 거리로 경계 판정(LLM 0회). 요약 모델 사용. 예산은 세그먼트 중요도 비율로 배분",
      opts: [{ key: "targetChars", label: "목표 세그먼트(자)", type: "number", ph: "10000" },
             { key: "maxChars", label: "최대(자)", type: "number", ph: "20000" },
             { key: "minChars", label: "최소(자)", type: "number", ph: "2000" },
             MODEL_OPTS.transcribe, MODEL_OPTS.summary, MODEL_OPTS.importance, MODEL_OPTS.generation] },
    cluster: {
      desc: "응집형 클러스터링(순서 무관) → 클러스터마다 원문으로 생성(DEV-417). k = min(LLM 개념 수, 예산÷클러스터당 문항, 청크 수−1) — 개념 추출은 문서 전문 1회(크기 제한 있음). 문항 수는 청크 수와 무관하게 min(개념 수, 예산)을 클러스터 분량에 비례해 나눈다",
      // k 결정 방식(dendrogram·leiden)과 Leiden 해상도·이웃 수는 일단 UI 에서 뺐다 — 서버는 계속 받고 기본은 concepts(채택)
      opts: [{ key: "quizzesPerCluster", label: "클러스터당 최소 문항", type: "number", ph: "1", hint: "나머지는 분량 비례 배분" },
             // 요약 모델은 넣지 않는다 — k 결정 방식이 UI 에서 concepts 고정이라 dendrogram·leiden 의 학습 목표 요약이 돌지 않는다
             MODEL_OPTS.transcribe, MODEL_OPTS.concept, MODEL_OPTS.generation] },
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
    if (o.type === "model") {
      const choices = modelChoices(o.source);
      const extra = has && !choices.includes(value) ? [value] : [];  // 저장된 값이 목록에서 빠져도 보이게
      return `<label><span class="k">${esc(o.label)}${o.hint ? ` <span class="hint">${esc(o.hint)}</span>` : ""}</span><select ${attrs}><option value="">(기본: ${esc(modelDefault(o.source))})</option>${[...extra, ...choices].map(v => `<option value="${esc(v)}"${has && value === v ? " selected" : ""}>${esc(v)}</option>`).join("")}</select></label>`;
    }
    return `<label><span class="k">${esc(o.label)}${o.hint ? ` <span class="hint">${esc(o.hint)}</span>` : ""}</span><input type="number" ${attrs} placeholder="${esc(o.ph || "")} (기본)"${o.step ? ` step="${o.step}"` : ""} value="${has ? esc(value) : ""}"></label>`;
  }
  function renderSlots() {
    const keys = slotKeys();
    $("slots").innerHTML = slots.length
      ? slots.map((sl, i) => {
          const spec = PIPELINE_SPECS[sl.pipeline] || { opts: [] };
          const shown = spec.opts.filter(o => o.source !== "transcribe" || isTranscribed($("file").value));
          const opts = shown.length ? shown.map(o => slotOptionField(i, o, (sl.options || {})[o.key])).join("") : '<div class="hint">옵션 없음</div>';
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
      else if (type === "model") { value = el.value; if (value === "") return; }
      else { if (el.value === "") return; value = +el.value; }
      slots[i].options[key] = value;
    });
  }
  function saveSlots() { setPref(PREF.slots, JSON.stringify(slots)); }

  /* ---------- 공통 조건 · 청킹 ---------- */
  const setSplit = (min, max, force) => { $("spMin").value = min; $("spMax").value = max; $("spForce").value = force; };
  $("presetDefault").onclick = () => setSplit(300, 3000, 100);
  $("presetRecipe").onclick = () => setSplit(500, 3000, 150);
  // 역할별 모델 드롭다운 후보 — 서버 기본 모델이 목록에 없으면 맨 앞에 끼운다. any 는 생성+요약 합집합(중복 제거)
  const withDefault = (list, def) => !def || list.includes(def) ? list : [def, ...list];
  function modelChoices(source) {
    const c = config || {};
    if (source === "summary") return withDefault(c.summaryModels || [], c.defaultSummaryModel);
    if (source === "transcribe") return withDefault(c.transcribeModels || [], c.defaultTranscribeModel);
    const gens = withDefault(c.generationModels || [], c.defaultGenerationModel);
    if (source === "any") return [...gens, ...withDefault(c.summaryModels || [], c.defaultSummaryModel).filter(v => !gens.includes(v))];
    return gens;
  }
  // "(기본)" 이 실제로 뜻하는 서버 기본값 — 운영 설정과 같다
  function modelDefault(source) {
    const c = config || {};
    if (source === "summary") return c.defaultSummaryModel || "서버 설정";
    if (source === "transcribe") return c.defaultTranscribeModel || "서버 설정";
    if (source === "any") return "생성 모델";
    return c.defaultGenerationModel || "운영 생성 모델";
  }
  function renderModels(c) {
    try {
      const s = JSON.parse(pref(PREF.split) || "{}");
      $("spMin").value = s.minChars || ""; $("spMax").value = s.maxChars || ""; $("spForce").value = s.forceMergeChars || "";
    } catch (e) { /* 손상된 저장값 — 기본값 */ }
    $("budget").value = pref(PREF.budget) || "";
    // 비우면 서버가 운영 생성 예산(defaultTotalBudget)을 쓴다 — 플레이스홀더로 그 값을 보여준다
    if (c.defaultTotalBudget) $("budget").placeholder = c.defaultTotalBudget + " (운영 기본)";
  }
  // selectId: 소스 준비 카드에서 방금 확보한 fileId — 목록을 다시 읽은 뒤 그 항목을 선택한다.
  // 실행이 받는 형식 — md·txt는 서버가 분할, pdf·ppt·pptx는 페이지 텍스트 변환(운영 DEV-422 경로)으로 청크를 만든다. 목록 API가 형식 하나씩이라 병렬로 불러 합친다.
  const SPLIT_TYPES = ["MD", "TXT"], TRANSCRIBED_TYPES = ["PDF", "PPT", "PPTX"];
  const FILE_TYPES = [...SPLIT_TYPES, ...TRANSCRIBED_TYPES];
  let fileTypes = {};       // fileId → 형식 (텍스트 변환 안내·진행 표시용)
  const isTranscribed = fileId => TRANSCRIBED_TYPES.includes(fileTypes[fileId]);
  function syncSplitNote() { $("splitNote").hidden = !isTranscribed($("file").value); renderSlots(); }  // 변환 옵션은 pdf·ppt·pptx 일 때만 슬롯에 보인다
  async function loadFiles(selectId) {
    showErr("formErr", "");
    setBadge("sFiles", "조회 중…", "wait");
    try {
      const lists = await Promise.all(FILE_TYPES.map(t => api("GET", "/api/dev/workbench/files?fileType=" + t)));
      const files = lists.flatMap((l, i) => l.files.map(f => ({ ...f, type: FILE_TYPES[i] })))
        .sort((a, b) => (b.createdAt || "").localeCompare(a.createdAt || ""));
      fileTypes = Object.fromEntries(files.map(f => [f.fileId, f.type]));
      const keep = typeof selectId === "string" ? selectId : $("file").value;
      $("file").innerHTML = files.length
        ? files.map(f => `<option value="${esc(f.fileId)}">[${f.type}] ${esc(f.name)} · ${(f.fileSize / 1024).toFixed(1)}KB · ${esc((f.createdAt || "").slice(0, 10))}</option>`).join("")
        : '<option value="">(파일 없음 — 위 소스 준비 카드나 앱에서 업로드/노션 연동 후 새로고침)</option>';
      if (keep && fileTypes[keep]) $("file").value = keep;
      syncSplitNote();
      const counts = FILE_TYPES.map((t, i) => lists[i].files.length ? `${t} ${lists[i].files.length}` : "").filter(Boolean);
      setBadge("sFiles", counts.join(" · ") || "0개", "ok");
    } catch (e) { setBadge("sFiles", "실패", "err"); showErr("formErr", e.message); }
  }
  $("btnFiles").onclick = () => loadFiles();
  $("file").onchange = syncSplitNote;

  /* ---------- 소스 준비: 파일 업로드 · 노션 → 콘텐츠 (서버 워크플로우 탭 2~4단계 축약, 이 탭 토큰·api() 래퍼 사용) ---------- */
  let connections = [];     // GET /api/connections 결과
  let selectedConn = "";    // 목록 클릭으로 고른 connectionId (비면 단일 연결 자동)
  let pageItems = [];       // 노션 페이지 목록(전 페이지 합침)
  let authPoll = null;      // 인가 후 연결 개수 변화 감지 타이머

  // 확보한 콘텐츠 → 실행 카드 파일 목록 갱신 + 자동 선택. 노션 변환·업로드 둘 다 여기로 모인다.
  async function onSourceReady(content, badgeId) {
    setBadge(badgeId, `완료 · ${content.fileType} · ${content.name}`, "ok");
    await loadFiles(content.fileId);
    if ($("file").value !== content.fileId) showErr("sourceErr", "확보는 됐지만 실행 목록에 없습니다(fileType " + content.fileType + ") — 실행은 " + FILE_TYPES.join("·") + "만 받습니다");
    else $("form").scrollIntoView({ behavior: "smooth", block: "start" });
  }

  /* 파일 업로드 — presign → S3 직접 PUT → complete. .md는 브라우저가 MIME을 비우는 경우가 많아 확장자로 보정한다(e2e.js MIME_BY_EXT와 같은 값). */
  const MIME_BY_EXT = { md: "text/markdown", markdown: "text/markdown", txt: "text/plain", pdf: "application/pdf",
    ppt: "application/vnd.ms-powerpoint", pptx: "application/vnd.openxmlformats-officedocument.presentationml.presentation" };
  $("fileInput").onchange = () => { $("btnUpload").disabled = !$("fileInput").files.length; };
  $("btnUpload").onclick = async () => {
    const file = $("fileInput").files[0];
    if (!file) return;
    showErr("sourceErr", "");
    const contentType = file.type || MIME_BY_EXT[file.name.split(".").pop().toLowerCase()] || "application/octet-stream";
    try {
      setBadge("sUpload", "presign 요청 중…", "wait");
      const p = await api("POST", "/api/content/files/presign", { fileName: file.name, contentType, fileSize: file.size });
      setBadge("sUpload", "S3 업로드 중…", "wait");
      let put;
      try { put = await fetch(p.uploadUrl, { method: "PUT", headers: { "Content-Type": contentType }, body: file }); }
      catch (e) { throw new Error("S3 PUT 실패 — 버킷 CORS에 " + location.origin + " PUT 허용 여부 확인 (" + e + ")"); }
      if (!put.ok) throw new Error("S3 PUT 실패 " + put.status);
      setBadge("sUpload", "complete 요청 중…", "wait");
      const c = await api("POST", "/api/content/files/" + encodeURIComponent(p.contentId) + "/complete", { fileName: file.name });
      await onSourceReady(c, "sUpload");
    } catch (e) { setBadge("sUpload", "실패", "err"); showErr("sourceErr", e.message); }
  };

  /* 노션 연결 */
  function renderConnList() {
    if (connections.length < 2) { $("connList").innerHTML = ""; return; }   // 1개면 자동 선택 — 목록 불필요
    $("connList").innerHTML = connections.map(c => {
      const on = c.connectionId === selectedConn;
      return `<div class="tree-root"><div class="tree-row${on ? " selected" : ""}" data-conn="${esc(c.connectionId)}">
        <span>${on ? "✅" : "🗂"}</span>
        <div><div class="title">${esc(c.workspaceName || "(이름 없음)")}</div>
          <div class="muted pid">${esc(c.connectionId)}${on ? " — 선택됨" : " (클릭해서 선택)"}</div></div>
      </div></div>`;
    }).join("");
    $("connList").querySelectorAll("[data-conn]").forEach(el => { el.onclick = () => { selectedConn = el.dataset.conn; renderConnList(); }; });
  }
  // 반환값은 연결 개수(실패 -1) — 인가 감지는 "개수 증가"로 본다(같은 워크스페이스 재인가는 개수 불변).
  async function refreshConnections(quiet = false) {
    try {
      connections = await api("GET", "/api/connections", undefined, { quiet });
      if (!connections.some(c => c.connectionId === selectedConn)) selectedConn = connections.length === 1 ? connections[0].connectionId : "";
      renderConnList();
      setBadge("sConn", connections.length === 1 ? "연결됨 · " + (connections[0].workspaceName || "1개")
        : connections.length ? `연결됨 · ${connections.length}개 — 아래에서 선택` : "연결 없음", connections.length ? "ok" : "wait");
      return connections.length;
    } catch (e) { setBadge("sConn", "조회 실패", "err"); showErr("sourceErr", e.message); return -1; }
  }
  function resolveConnectionId() { return selectedConn || (connections.length === 1 ? connections[0].connectionId : null); }
  $("btnConnList").onclick = () => { showErr("sourceErr", ""); refreshConnections(); };
  $("btnConnect").onclick = async () => {
    showErr("sourceErr", "");
    const win = window.open("", "_blank");   // 팝업 차단을 피하려고 클릭 동기 구간에서 먼저 연다
    try {
      const baseline = await refreshConnections(true);
      const { authorizeUrl } = await api("GET", "/api/connections/notion/authorize-url");
      win.location = authorizeUrl;
      setBadge("sConn", "인가 대기 중…", "wait");
      clearInterval(authPoll);
      let tries = 0;
      authPoll = setInterval(async () => {
        if (++tries > 40) { clearInterval(authPoll); setBadge("sConn", "감지 시간 초과 — 워크스페이스 버튼으로 확인", "err"); return; }
        const n = await refreshConnections(true);
        if (n > Math.max(baseline, 0)) clearInterval(authPoll);
      }, 3000);
    } catch (e) { win.close(); setBadge("sConn", "실패", "err"); showErr("sourceErr", e.message); }
  };

  /* 노션 페이지 목록 → 콘텐츠 */
  $("btnSync").onclick = async () => {
    showErr("sourceErr", "");
    const id = resolveConnectionId();
    if (!id) { showErr("sourceErr", connections.length > 1 ? "워크스페이스를 선택하세요" : "노션 연결이 없습니다 — [워크스페이스]로 확인하거나 [연결 추가]"); return; }
    try {
      setBadge("sPages", "동기화 요청 중…", "wait");
      await api("POST", "/api/connections/" + encodeURIComponent(id) + "/sync");
      setBadge("sPages", "동기화 시작됨 — 잠시 후 페이지 목록", "ok");
    } catch (e) {
      // 409는 이미 진행 중이라는 에러 계약 — 목록 조회로 상태를 보면 된다.
      setBadge("sPages", e.status === 409 ? "이미 동기화 중" : "실패", "err");
      if (e.status !== 409) showErr("sourceErr", e.message);
    }
  };
  async function fetchPageList() {
    showErr("sourceErr", "");
    setBadge("sPages", "조회 중…", "wait");
    const q = selectedConn ? "&connectionId=" + encodeURIComponent(selectedConn) : "";
    try {
      const acc = [];
      let pageNo = 0, r;
      do {
        r = await api("GET", "/api/content/sources/notion/items?page=" + pageNo + "&size=200" + q);
        acc.push(...(r.items || []));
        pageNo++;
      } while (r.hasNext);
      pageItems = acc;
      const msg = { COMPLETED: [`성공 · ${r.totalElements}개`, "ok"], IN_PROGRESS: ["동기화 진행 중 — 잠시 후 다시", "wait"],
                    FAILED: ["동기화 실패 — 재동기화", "err"], NEVER_SYNCED: ["동기화 필요", "err"] }[r.status] || [r.status, ""];
      setBadge("sPages", msg[0], msg[1]);
      renderPageList();
    } catch (e) { pageItems = []; renderPageList(); setBadge("sPages", e.status === 409 ? "409 연결 필요" : "실패", "err"); showErr("sourceErr", e.message); }
  }
  function renderPageList() {
    const f = $("pageFilter").value.trim().toLowerCase();
    const shown = pageItems.filter(p => !f || (p.title || "").toLowerCase().includes(f));
    $("pageCount").textContent = pageItems.length ? `${shown.length}/${pageItems.length}개` : "";
    $("pageList").innerHTML = shown.map(p => `<div class="tree-root"><div class="tree-row page-item" data-id="${esc(p.id)}">
      <span>📄</span><div><div class="title">${esc(p.title) || "(제목 없음)"}</div><div class="muted pid">${esc(p.id)}</div></div></div></div>`).join("");
    $("pageList").querySelectorAll(".page-item").forEach(el => { el.onclick = () => {
      $("pageInput").value = el.dataset.id; $("pageInput").dispatchEvent(new Event("input"));
    }; });
  }
  $("btnPages").onclick = fetchPageList;
  $("pageFilter").oninput = renderPageList;
  function extractPageId(s) {
    const m = (s || "").replace(/-/g, "").match(/[0-9a-f]{32}/i);
    return m ? m[0].replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, "$1-$2-$3-$4-$5").toLowerCase() : null;
  }
  $("pageInput").oninput = () => { $("btnNotionContent").disabled = !extractPageId($("pageInput").value); };
  $("btnNotionContent").onclick = async () => {
    showErr("sourceErr", "");
    const notionPageId = extractPageId($("pageInput").value);
    if (!notionPageId) return;
    try {
      setBadge("sNotion", "변환 중…", "wait");
      const c = await api("POST", "/api/content/notion", { connectionId: resolveConnectionId(), notionPageId });
      await onSourceReady(c, "sNotion");
    } catch (e) { setBadge("sNotion", "실패", "err"); showErr("sourceErr", e.message); }
  };

  /* ---------- 실행 ---------- */
  $("btnRun").onclick = async () => {
    showErr("formErr", "");
    const fileId = $("file").value;
    if (!fileId) return showErr("formErr", "파일을 선택하세요");
    if (!slots.length) return showErr("formErr", "슬롯을 하나 이상 추가하세요");
    readSlotOptions(); saveSlots();
    // 실행 단위 모델은 보내지 않는다 — 서버 기본(운영 설정)을 쓰고 슬롯 옵션이 호출별로 덮어쓴다
    const body = { fileId, slots: slots.map(sl => ({ pipeline: sl.pipeline, options: sl.options || {} })) };
    if ($("budget").value) body.totalBudget = +$("budget").value;
    setPref(PREF.budget, $("budget").value);
    const split = {};
    if ($("spMin").value) split.minChars = +$("spMin").value;
    if ($("spMax").value) split.maxChars = +$("spMax").value;
    if ($("spForce").value) split.forceMergeChars = +$("spForce").value;
    if (Object.keys(split).length && !isTranscribed(fileId)) body.split = split;   // 텍스트 변환 청크에는 병합 값이 적용되지 않는다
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
      const r = await request("GET", path, undefined, { quiet: true });
      run = r.json;
      renderStatus(run);
      if (run.status === "RUNNING") { timer = setTimeout(() => poll(runId), 2000); return; }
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
      if (o.type === "model") return { label: o.label, text: has ? options[o.key] : modelDefault(o.source), isDefault: !has };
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
  // 슬롯별 청크 수 — 텍스트 변환 실행은 슬롯(변환 모델)마다 다를 수 있다. 없으면 실행 청크 수
  const chunkCountOf = (r, key) => (r.slotChunkCounts && r.slotChunkCounts[key] != null) ? r.slotChunkCounts[key] : (r.chunkCount || 0);
  const chunkText = r => {
    const counts = Object.values(r.slotChunkCounts || {});
    return counts.length && new Set(counts).size > 1
      ? ` · 청크 슬롯별 (${Object.entries(r.slotChunkCounts).map(([k, v]) => `${k} ${v}`).join(", ")})`
      : ` · 청크 ${r.chunkCount}`;
  };
  // 슬롯 키 → 파이프라인 id (옛 결과는 키가 곧 파이프라인)
  const slotOf = (r, key) => (r.slots || []).find(x => x.key === key);
  const pipelineOf = (r, key) => { const sl = slotOf(r, key); return sl ? sl.pipeline : key; };
  const slotTitle = (r, key) => { const sl = slotOf(r, key); return sl ? optionSummary(sl.pipeline, sl.options) : ""; };

  function renderStatus(r) {
    showErr("runErr", "");
    $("runId").textContent = (r.label ? `${r.label} · ` : "") + r.runId
      + (r.transcribeModelId || isTranscribed(r.fileId) ? " · 페이지 텍스트 변환" + (r.transcribeModelId ? ` (기본 ${r.transcribeModelId})` : "")
        : r.split ? ` · 청킹 ${r.split.minChars ?? "-"}/${r.split.maxChars ?? "-"}/${r.split.forceMergeChars ?? "-"}` : " · 청킹 기본")
      + (isTranscribed(r.fileId) && r.status === "RUNNING" && !r.chunkCount ? " · 텍스트 변환 중…(캐시 없으면 수 분)" : chunkText(r))
      + (r.costs && r.costs.transcribe ? ` · 텍스트 변환 비용 $${Number(r.costs.transcribe.costUsd).toFixed(4)} (${r.costs.transcribe.llmCalls}건)` : "");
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

    // 타임라인 — 청크 축 위 그룹 경계 (cluster는 청크마다 소속 클러스터 번호). 슬롯마다 청크 수가 다를 수 있어(변환 모델별) 트랙은 자기 청크 수를 쓴다
    const n = r.chunkCount || 0;
    const trackOf = id => {
      const groups = groupsOf(id);
      const n = chunkCountOf(r, id);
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
      ok.map(id => `<div>${dot(pipelineOf(r, id))}${esc(id)}${chunkCountOf(r, id) !== n ? ` <span class="hint">청크 ${chunkCountOf(r, id)}</span>` : ""}</div><div class="track">${trackOf(id)}</div>`).join("");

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

    // 메타 — semantic 거리·cluster k 결정·LLM 호출
    const metaOf = id => {
      const meta = r.pipelines[id].meta || {};
      let html = "";
      if (meta.distances) {
        const cuts = new Set(meta.finalCuts || []);
        const max = Math.max(...meta.distances, 1e-9);
        html += `<div class="muted">인접 거리 (1−cos) · median ${num(meta.median)} · MAD ${num(meta.mad)} · target/max/min ${meta.targetChars}/${meta.maxChars}/${meta.minChars}${meta.oversizedSegments && meta.oversizedSegments.length ? " · 과대 세그먼트 " + esc(meta.oversizedSegments.join(",")) : ""}</div>` +
          `<div class="bars">${meta.distances.map((d, i) => `<i class="${cuts.has(i) ? "cut" : ""}" style="height:${(d / max * 100).toFixed(0)}%" title="청크 ${i}|${i + 1}: ${num(d)}"></i>`).join("")}</div>`;
      }
      if (meta.budget !== undefined && !meta.concepts && !meta.distances) {
        html += `<div class="muted">예산 ${esc(meta.budget)}문항 지시 적용</div>`;
      }
      if (meta.kMethod) {
        html += `<div class="muted">학습 목표 (${meta.learningGoalSource === "summaries" ? "청크 그룹 요약" : "개념 추출"})</div><div>${esc(meta.learningGoal || "")}</div>` +
          `<div class="muted top-gap">k 결정 ${esc(meta.kMethod)} · k=${esc(meta.k)} (${esc(meta.kSource)})${meta.conceptCount !== undefined ? ` · 개념 ${esc(meta.conceptCount)}개` : ""} · 급증점 제안 k=${esc(meta.dendrogramK)}${meta.communities !== undefined ? ` · Leiden 커뮤니티 ${esc(meta.communities)}개(이웃 ${esc(meta.leidenNeighbors)}, 해상도 ${esc(meta.leidenResolution)})${meta.mergedToCap ? " → 상한까지 병합" : ""}` : ""} · 문항 배분 ${meta.plannedCounts ? `[${esc(meta.plannedCounts.join(", "))}]` : `클러스터당 ${esc(meta.quizzesPerCluster)}`} · 학습 목표 ${meta.injectLearningGoal ? "주입" : "미주입"}${meta.emptyClusters && meta.emptyClusters.length ? " · 빈 클러스터 " + esc(meta.emptyClusters.join(",")) : ""}</div>`;
        if (meta.mergeDistances && meta.mergeDistances.length) {
          const h = meta.mergeDistances, max = Math.max(...h, 1e-9), cut = h.length - meta.k;
          html += `<div class="muted top-gap">병합 거리 (응집형 순서) · ✂ = 현재 k 위치, 제안 k=${esc(meta.dendrogramK)}</div>` +
            `<div class="bars">${h.map((d, i) => `<i class="${i === cut ? "cut" : ""}" style="height:${(d / max * 100).toFixed(0)}%" title="병합 ${i + 1}: ${num(d)} → 남은 클러스터 ${h.length - i}"></i>`).join("")}</div>`;
        }
        if (meta.concepts) html += `<ol>${meta.concepts.map(x => `<li>${esc(x)}</li>`).join("")}</ol>`;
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
