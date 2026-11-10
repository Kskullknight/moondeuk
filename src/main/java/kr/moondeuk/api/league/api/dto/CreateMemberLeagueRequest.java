package kr.moondeuk.api.league.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

// 사용자 리그 개설(리그 v3.1). 검증은 서비스가 계약 코드(LEAGUE_INVALID_TITLE·PERIOD·NICKNAME)로 한다 — Bean Validation 을 쓰지 않는다.
// 시각은 분 단위로 쓴다(초·밀리초는 서버가 버림).
public record CreateMemberLeagueRequest(
        @Schema(description = "리그 제목(trim 후 1~200자). 리그 문제집 이름으로도 쓴다", example = "토익 단어 리그") String title,
        @Schema(description = "참가 방식", allowableValues = {"PUBLIC", "CODE"}) String joinMode,
        @Schema(description = "개설자의 리그 닉네임(trim 후 1~30자) — 개설자는 자동 첫 참가자", example = "문득이") String nickname,
        @Schema(description = "출제 자료 — fileIds(새로 생성, POST /api/reviews 의 folders[] 한 항목과 같은 의미) 또는 "
                + "folderId(내 기존 문제집 복사) 둘 중 하나") Folder folder,
        @Schema(description = "바로 시작 — 퀴즈 생성이 끝난 순간 시작한다(startsAt 무시). null 은 false", example = "false") Boolean startNow,
        @Schema(description = "시작 시각 — startNow=false 면 필수. now < startsAt ≤ now+30일", example = "2026-10-28T12:30:00Z") Instant startsAt,
        @Schema(description = "종료 시각(필수). 예약 시작: 시작 후 1시간~14일 / 바로 시작: now+1시간 ~ now+14일",
                example = "2026-10-30T14:00:00Z") Instant endsAt) {

    // fileIds 와 folderId 는 둘 중 하나만(둘 다·둘 다 없음 400).
    public record Folder(
            @Schema(description = "업로드된 파일(콘텐츠) ID 목록 — 새로 생성") List<String> fileIds,
            @Schema(description = "업로드 출처 — POST /api/reviews 와 같음", allowableValues = {"image", "file"}) String sourceType,
            @Schema(description = "내 기존 문제집 ID — 생성 없이 복사해 바로 연다(크레딧 없음). 활성 문항 1개 이상") String folderId) {
    }
}
