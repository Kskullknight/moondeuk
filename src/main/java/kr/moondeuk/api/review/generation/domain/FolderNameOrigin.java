package kr.moondeuk.api.review.generation.domain;

// 잡 폴더명의 출처(DEV-567) — 사용자가 요청에 넣은 이름(USER)은 AI 제목으로 덮어쓰지 않는다(수동 우선).
// AUTO 는 파일명·노션 제목·사진 규칙 등 서버가 임시로 붙인 이름.
public enum FolderNameOrigin {
    USER,
    AUTO
}
