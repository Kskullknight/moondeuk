package kr.moondeuk.api.league.repository;

import java.time.Instant;
import java.util.Optional;

// 퀴즈 가져가기 기록(리그 v3) — (리그, 회원)마다 가져간 복사본 폴더 하나.
public interface LeagueImportRepository {
    Optional<String> findFolderId(String leagueId, String memberId);

    // 없으면 넣고, 있으면(복사본을 지워 다시 가져간 경우) 새 폴더로 바꾼다
    void upsert(String leagueId, String memberId, String folderId, Instant now);
}
