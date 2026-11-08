package kr.moondeuk.api.push.restart.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface LockscreenRestartTargetReader {

    /** LA_RESTART 토큰이 있고 탈퇴하지 않았으며, 토큰 갱신이나 채점이 activeSince 이후인 멤버. */
    List<String> findTargetMemberIds(Instant activeSince);

    Optional<String> findFolderId(String quizId);
}
