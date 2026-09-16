/* 문득 개발자 콘솔 — 탭별 API 클라이언트 팩토리.
 *
 * 모듈 전역 상태 없음: 토큰·로그 패널은 전부 팩토리가 만든 클로저 안에만 산다.
 * 탭마다 createApiClient({ storageKey, logEl })를 한 번씩 호출해 서로 다른 인스턴스를 쓴다(탭 간 공유 0).
 *
 * call(method, path, body, { auth = true, quiet = false })
 *   - 구 E2E 하네스 call()과 같은 의미: 절대 throw 하지 않고 { status, json, text, location }을 돌려준다.
 *     네트워크 오류는 status 0 + text에 오류 문자열.
 *   - body가 FormData면 Content-Type을 붙이지 않는다(브라우저가 boundary 포함 헤더를 직접 붙임).
 *   - quiet가 아니면 logEl에 요청/응답 원문을 details로 쌓는다(최신이 위).
 */
(function () {
  "use strict";

  function pretty(v) {
    try { return JSON.stringify(typeof v === "string" ? JSON.parse(v) : v, null, 2); }
    catch (e) { return String(v); }
  }

  function escapeHtml(s) {
    return String(s ?? "").replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]);
  }

  window.createApiClient = function createApiClient({ storageKey, logEl }) {
    let tokens = null;
    try { tokens = JSON.parse(localStorage.getItem(storageKey) || "null"); } catch (e) { tokens = null; }

    function getTokens() { return tokens; }

    function setTokens(t) {
      tokens = t || null;
      try {
        if (tokens) localStorage.setItem(storageKey, JSON.stringify(tokens));
        else localStorage.removeItem(storageKey);
      } catch (e) { /* 저장 불가 환경(프라이빗 창 등) — 메모리에만 유지 */ }
    }

    function clear() { setTokens(null); }

    // entry: { method, path, status, ms, reqBody?, resText?, location? }
    function log(entry) {
      if (!logEl) return;
      if (logEl.firstElementChild?.tagName === "P") logEl.innerHTML = "";
      const cls = entry.status >= 500 ? "st-5xx" : entry.status >= 400 ? "st-4xx" : entry.status >= 200 ? "st-2xx" : "st-4xx";
      const d = document.createElement("details");
      d.open = true;
      d.innerHTML = `<summary class="log-meta">[${new Date().toLocaleTimeString()}] ${escapeHtml(entry.method)} ${escapeHtml(entry.path)}
        → <span class="${cls}">${entry.status || "네트워크 오류"}</span> (${entry.ms ?? 0}ms)</summary>
        ${entry.reqBody !== undefined ? `<pre>요청 본문:\n${escapeHtml(pretty(entry.reqBody))}</pre>` : ""}
        ${entry.location ? `<pre>Location: ${escapeHtml(entry.location)}</pre>` : ""}
        <pre>응답 본문:\n${entry.resText ? escapeHtml(pretty(entry.resText)) : "(없음)"}</pre>`;
      logEl.prepend(d);
    }

    async function call(method, path, body, { auth = true, quiet = false } = {}) {
      const headers = {};
      const isForm = typeof FormData !== "undefined" && body instanceof FormData;
      if (body !== undefined && !isForm) headers["Content-Type"] = "application/json";
      if (auth && tokens?.accessToken) headers["Authorization"] = "Bearer " + tokens.accessToken;
      const t0 = performance.now();
      let status = 0, text = "", location = null;
      try {
        const r = await fetch(path, { method, headers,
          body: body === undefined ? undefined : (isForm ? body : JSON.stringify(body)) });
        status = r.status; text = await r.text(); location = r.headers.get("Location");
      } catch (e) { text = String(e); }
      const ms = Math.round(performance.now() - t0);
      let json = null; try { json = JSON.parse(text); } catch (e) { json = null; }
      if (!quiet) {
        const reqBody = isForm
          ? "(multipart) " + [...body.entries()].map(([k, v]) => `${k}=${v.name ?? v} (${v.size ?? "?"}B)`).join(", ")
          : body;
        log({ method, path, status, ms, reqBody, resText: text, location });
      }
      return { status, json, text, location };
    }

    return { call, getTokens, setTokens, clear, log };
  };
})();
