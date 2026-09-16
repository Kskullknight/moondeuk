/* 문득 개발자 콘솔 — 구글 로그인 버튼 마운트.
 *
 * window.mountGoogleLogin({ clientId, container, onIdToken })
 *   GIS(accounts.google.com/gsi/client) initialize + renderButton. 콜백은 credential(ID 토큰 JWT)만 넘긴다.
 *
 * ⚠ GIS는 페이지 싱글턴이다 — google.accounts.id.initialize()의 콜백은 페이지에 하나뿐이다. 그래서 여기서는
 *   컨테이너별 onIdToken을 등록해 두고, GIS 콜백이 오면 **그 순간 화면에 보이는 컨테이너**(hidden 섹션 밖)의
 *   핸들러로 넘긴다. 보이는 탭의 버튼만 클릭할 수 있으므로 다른 탭 토큰이 섞이지 않는다.
 *   이 등록표가 탭 간 유일한 공유 자원이다(콘솔의 다른 상태는 전부 탭 로컬). 탭 스크립트는 페이지 로드 때 미리
 *   마운트해 두고(숨긴 탭에서도 iframe은 미리 로드된다 → 탭을 열면 ~40ms 안에 완성된 버튼이 보인다),
 *   `dev:tab-shown` 때 다시 호출해도 된다(이미 그려져 있으면 다시 그리지 않는다).
 *
 * GIS 스크립트가 아직 안 실렸으면 200ms 간격으로 최대 ~10초 기다린다.
 */
(function () {
  "use strict";

  const handlers = new Map(); // container → onIdToken
  const isShown = el => el.isConnected && el.getClientRects().length > 0;

  function route(credential) {
    const shown = Array.from(handlers.entries()).find(([el]) => isShown(el));
    const target = shown || Array.from(handlers.entries()).pop();
    if (target) target[1](credential);
  }

  window.mountGoogleLogin = function mountGoogleLogin({ clientId, container, onIdToken }) {
    if (!container) return;
    if (!clientId) { container.textContent = "구글 클라이언트 ID 없음 — /api/dev/config 확인"; return; }
    handlers.set(container, onIdToken);
    let tries = 0;
    (function attempt() {
      if (!window.google?.accounts?.id) {
        if (++tries > 50) { container.textContent = "GIS 스크립트 로드 실패 (네트워크 확인)"; return; }
        setTimeout(attempt, 200);
        return;
      }
      google.accounts.id.initialize({ client_id: clientId, callback: resp => route(resp.credential) });
      if (container.querySelector("iframe")) return; // 이미 그려짐 — 비우고 다시 그리면 화면이 튄다
      container.innerHTML = "";
      google.accounts.id.renderButton(container, { theme: "filled_black", size: "medium", text: "signin_with" });
      const iframe = container.querySelector("iframe");
      if (iframe) guard(container, iframe);
    })();
  };

  // GIS는 먼저 DOM 자리표시 버튼(검정 32px)을 그리고, 진짜 버튼인 iframe을 두 단계로 놓는다:
  // ① 자리표시 버튼 아래(top≈26px, 높이 44px, 아직 흰 배경) → ② 한 프레임 뒤 margin -6px로 끌어올려 자리표시를 덮음.
  // 그 과정에서 생기는 세 가지 눈에 띄는 현상을 막는다.
  //  - ①의 흰 iframe이 버튼 아래로 삐져나오는 흰 띠 → iframe이 컨테이너 상단 이상으로 올라온(②) 뒤에만 보인다(.gsi-loading).
  //  - ②에서 GIS가 자리표시 버튼을 즉시 치우는데 iframe 내용은 몇 프레임 뒤에 그려져 버튼이 비어 보이는 깜빡임
  //    → 자리표시 버튼의 복제본(클릭 불가)을 밑에 깔아 두었다가 안착 1초 뒤 치운다.
  //  - 자리표시 버튼은 "Google Sans"가 없는 이 페이지에서 시스템 글꼴로 그려져 진짜 버튼과 글꼴이 달라 보인다
  //    → 글자는 투명하게 두고(어두운 버튼 + G 로고만) 진짜 버튼이 덮이며 글자가 나타나게 한다.
  // 끌어올림은 iframe이 아닌 감싸는 요소의 스타일로도 일어나므로 이벤트 대신 프레임마다 위치를 직접 확인한다.
  // 컨테이너가 숨겨져 있는 동안(미리 마운트한 탭)은 시간을 세지 않고 기다리고, 보인 뒤 2초 안에 안착이 안 잡히면 무조건 보인다.
  function guard(container, iframe) {
    container.classList.add("gsi-loading");
    const placeholder = Array.from(iframe.parentElement.children).find(el => el !== iframe);
    let ghost = null;
    if (placeholder) {
      placeholder.querySelectorAll("span").forEach(el => { el.style.color = "transparent"; });
      ghost = placeholder.cloneNode(true);
      ghost.setAttribute("aria-hidden", "true");
      ghost.style.cssText = "position:absolute;left:0;top:0;pointer-events:none;";
      container.style.position = "relative";
      container.insertBefore(ghost, container.firstChild);
    }
    let shownSince = null;
    (function watch() {
      if (!isShown(container)) { shownSince = null; requestAnimationFrame(watch); return; }
      if (shownSince === null) shownSince = performance.now();
      const r = iframe.getBoundingClientRect();
      const dy = r.top - container.getBoundingClientRect().top;
      const settled = r.height > 0 && dy <= 0;
      if (settled || performance.now() - shownSince > 2000) {
        container.classList.remove("gsi-loading");
        if (ghost) setTimeout(() => ghost.remove(), 1000);
        return;
      }
      requestAnimationFrame(watch);
    })();
  }
})();
