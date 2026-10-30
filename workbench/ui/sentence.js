/* 문득 개발자 콘솔 — 문장 청킹 추적 탭 (POST /api/dev/previews/sentence-split).
 * 워크벤치 sentence 파이프라인과 같은 SentenceChunker 로 청킹만 돌려(생성 0회) 문장 → 경계 거리 → 임계/컷 → 청크를 순서대로 보여준다.
 * 이 IIFE는 #tab-sentence 안의 DOM만 만지고 로그인·토큰·파일 목록·로그는 이 클로저 안에 산다(다른 탭과 공유 0).
 * 파일 목록은 GET /api/dev/workbench/files?fileType=MD|TXT|PDF|PPT|PPTX 를 형식별로 호출해 합친다. 변환 모델 후보는 /api/dev/config 의 transcribeModels.
 */
(function () {
  "use strict";
  const section = document.getElementById("tab-sentence");
  const $ = id => section.querySelector("#sc-" + id);
  const api = window.createApiClient({ storageKey: "dev.sentence.tokens", logEl: $("log") });
  const call = api.call;
  const loggedIn = () => !!api.getTokens()?.accessToken;

  const SPLIT_TYPES = ["MD", "TXT"];
  const TRANSCRIBED_TYPES = ["PDF", "PPT", "PPTX"];
  const FILE_TYPES = [...SPLIT_TYPES, ...TRANSCRIBED_TYPES];
  const OPTS = ["percentile", "maxChars", "minChars", "minFragmentChars", "window"];
  const PREF = "dev.sentence.opts";

  let config = null;      // /api/dev/config (첫 표시 때 1회)
  let fileTypes = {};     // fileId → 형식
  let last = null;        // 마지막 응답 JSON

  /* ---------- 공용 ---------- */
  function esc(s) { return String(s ?? "").replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]); }
  function num(v) { return v == null ? "–" : Number(v).toFixed(3); }
  function setBadge(id, text, cls) { const b = $(id); b.textContent = text; b.className = "badge" + (cls ? " " + cls : ""); }
  function showErr(id, msg) { const el = $(id); el.textContent = msg || ""; el.hidden = !msg; }
  function optNum(id) { const v = $(id).value.trim(); return v === "" ? undefined : Number(v); }
  const isTranscribed = fileId => TRANSCRIBED_TYPES.includes(fileTypes[fileId]);
  $("btnClearLog").onclick = () => { $("log").innerHTML = '<p class="muted">아직 요청 없음</p>'; };

  // 옵션 기억 — 마지막 입력값을 localStorage 에 두고 다시 열 때 채운다
  try { const saved = JSON.parse(localStorage.getItem(PREF) || "{}"); OPTS.forEach(k => { if (saved[k] != null) $(k).value = saved[k]; }); } catch (e) { /* 무시 */ }
  function saveOpts() { try { localStorage.setItem(PREF, JSON.stringify(Object.fromEntries(OPTS.map(k => [k, $(k).value])))); } catch (e) { /* 무시 */ } }
  OPTS.forEach(k => { $(k).oninput = saveOpts; });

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
    loadFiles();
  }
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
      const models = config.transcribeModels || [];
      $("trModel").innerHTML = `<option value="">(기본: ${esc(config.defaultTranscribeModel || "서버 설정")})</option>` + models.map(m => `<option value="${esc(m)}">${esc(m)}</option>`).join("");
      if (loggedIn()) loadFiles();
    }
    window.mountGoogleLogin({ clientId: config.googleClientId, container: $("gsi"), onIdToken: loginWithGoogle });
  }
  document.addEventListener("dev:tab-shown", e => { if (e.detail?.tab === "sentence") mountLogin(); });
  renderLogin();

  /* ---------- 파일 목록 (형식별 호출 후 합침) ---------- */
  async function loadFiles() {
    setBadge("sFiles", "조회 중…", "wait");
    const lists = await Promise.all(FILE_TYPES.map(t => call("GET", "/api/dev/workbench/files?fileType=" + t)));
    if (lists.some(r => r.status !== 200 || !Array.isArray(r.json?.files))) { setBadge("sFiles", "실패 " + lists.find(r => r.status !== 200)?.status, "err"); return; }
    const files = lists.flatMap((r, i) => r.json.files.map(f => ({ ...f, type: FILE_TYPES[i] })))
      .sort((a, b) => (b.createdAt || "").localeCompare(a.createdAt || ""));
    fileTypes = Object.fromEntries(files.map(f => [f.fileId, f.type]));
    const keep = $("file").value;
    $("file").innerHTML = files.length
      ? files.map(f => `<option value="${esc(f.fileId)}">[${f.type}] ${esc(f.name)} · ${(f.fileSize / 1024).toFixed(1)}KB · ${esc((f.createdAt || "").slice(0, 10))}</option>`).join("")
      : '<option value="">(파일 없음 — 서버 워크플로우 탭 4단계나 앱에서 업로드 후 새로고침)</option>';
    if (keep && fileTypes[keep]) $("file").value = keep;
    const counts = FILE_TYPES.map((t, i) => lists[i].json.files.length ? `${t} ${lists[i].json.files.length}` : "").filter(Boolean);
    setBadge("sFiles", counts.join(" · ") || "0개", "ok");
    syncTranscribe();
  }
  $("btnFiles").onclick = loadFiles;
  $("file").onchange = syncTranscribe;
  function syncTranscribe() { $("trRow").hidden = !isTranscribed($("file").value); updateButtons(); }
  function updateButtons() { $("btnRun").disabled = !(loggedIn() && $("file").value); }

  /* ---------- 실행 ---------- */
  $("btnRun").onclick = async () => {
    const fileId = $("file").value;
    if (!fileId) return;
    showErr("runErr", "");
    setBadge("sRun", isTranscribed(fileId) ? "텍스트 변환 + 임베딩 중…(캐시 없으면 수 분)" : "임베딩·청킹 중…", "wait");
    $("btnRun").disabled = true;
    const body = { fileId };
    OPTS.forEach(k => { const v = optNum(k); if (v !== undefined) body[k] = v; });
    if (isTranscribed(fileId) && $("trModel").value) body.transcribeModelId = $("trModel").value;
    const t0 = performance.now();
    const r = await call("POST", "/api/dev/previews/sentence-split", body);
    updateButtons();
    if (r.status !== 200 || !Array.isArray(r.json?.sentences)) {
      setBadge("sRun", "실패 " + r.status, "err");
      showErr("runErr", r.json?.message || r.json?.code || r.text || ("HTTP " + r.status));
      return;
    }
    last = r.json;
    setBadge("sRun", `문장 ${last.sentenceCount} → 청크 ${last.chunkCount} · ${((performance.now() - t0) / 1000).toFixed(1)}s`, "ok");
    render(last);
  };

  /* ---------- 결과 렌더 ---------- */
  function render(d) {
    $("result").hidden = false;
    const oversized = (d.oversizedSegments || []).length ? ` · <span class="err">과대 청크(max 초과, 문장 하나라 못 자름) ${esc(d.oversizedSegments.map(i => i + 1).join(","))}</span>` : "";
    $("summary").innerHTML =
      `<b>${esc(d.fileType)}</b>${d.transcribeModelId ? ` · 변환 모델 ${esc(d.transcribeModelId)}` : ""} · 원본 청크 ${d.sourceChunkCount} → 문장 ${d.sentenceCount} → <b>청크 ${d.chunkCount}</b>` +
      ` · 임계 p${esc(d.percentile)} = <b>${num(d.threshold)}</b> (초과만 컷) · 거리 median ${num(d.median)} · MAD ${num(d.mad)}` +
      ` · ${d.window > 1 ? `창 ${d.window} 평균` : "인접"} 거리 · 청크 max/min ${d.maxChars}/${d.minChars} · 문장 최소 ${d.minFragmentChars}자` +
      ` · 임계 컷 ${d.initialCuts.length} → 크기 보정 후 ${d.finalCuts.length}${oversized}`;

    // 거리 막대 — 임계선(점선)과 컷(✂). 막대 하나 = 문장 i|i+1 경계
    const max = Math.max(...d.distances, d.threshold, 1e-9);
    const initial = new Set(d.initialCuts), finals = new Set(d.finalCuts);
    $("bars").innerHTML =
      `<div class="thr" style="bottom:${(d.threshold / max * 100).toFixed(1)}%" title="임계 ${num(d.threshold)}"></div>` +
      d.distances.map((v, i) => `<i class="${finals.has(i) ? "cut" : initial.has(i) ? "merged" : ""}" style="height:${(v / max * 100).toFixed(0)}%" title="문장 ${i + 1}|${i + 2}: ${num(v)}${finals.has(i) ? " · 컷" : initial.has(i) ? " · 임계 초과였으나 크기 보정으로 병합" : ""}"></i>`).join("");

    // 추적 — 청크마다 문장을 순서대로, 문장 사이에 경계 거리와 컷 사유
    let html = "";
    d.chunks.forEach(c => {
      html += `<div class="sc-chunk"><div class="sc-head"><b>청크 ${c.index}</b> · 문장 ${c.sentenceStart + 1}–${c.sentenceEnd} (${c.sentenceEnd - c.sentenceStart}개) · ${c.chars}자 · 원본 청크 ${esc(c.sourceChunks.map(x => x + 1).join(","))}</div>`;
      for (let i = c.sentenceStart; i < c.sentenceEnd; i++) {
        const s = d.sentences[i];
        html += `<div class="sc-sent"><span class="sc-idx">[${s.index + 1}]</span><span class="sc-src muted">원본 ${s.sourceChunk + 1}${s.page ? " · " + esc(s.page) : ""} · ${s.chars}자</span><span class="sc-text">${esc(s.text)}</span></div>`;
        if (s.distanceToNext != null) {
          const isCut = s.cut === true, wasInitial = initial.has(i), over = s.distanceToNext > d.threshold;
          const reason = isCut ? (over ? "임계 초과 → 컷" : "임계 이하지만 max 초과 재분할 → 컷")
            : (wasInitial ? "임계 초과였으나 min 미만 병합 → 유지" : "임계 이하 → 유지");
          html += `<div class="sc-bound${isCut ? " sc-cut" : over ? " sc-over" : ""}"><span class="sc-d">d = ${num(s.distanceToNext)}</span><span class="sc-why">${isCut ? "✂ " : ""}${esc(reason)}</span></div>`;
        }
      }
      html += `</div>`;
    });
    $("trace").innerHTML = html;

    // 청크 전문 — 생성 입력이 되는 텍스트 그대로
    $("chunks").innerHTML = d.chunks.map(c => `<details class="sc-full"><summary>청크 ${c.index} · ${c.chars}자 · 문장 ${c.sentenceStart + 1}–${c.sentenceEnd}</summary><pre>${esc(c.text)}</pre></details>`).join("");
    $("raw").textContent = JSON.stringify(d, null, 2);
  }
  $("btnRaw").onclick = () => { $("raw").hidden = !$("raw").hidden; };
  $("btnDownload").onclick = () => {
    if (!last) return;
    const blob = new Blob([JSON.stringify(last, null, 2)], { type: "application/json" });
    const a = document.createElement("a"); a.href = URL.createObjectURL(blob); a.download = `sentence-split-${Date.now()}.json`; a.click(); URL.revokeObjectURL(a.href);
  };
})();
