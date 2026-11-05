package kr.moondeuk.api.league.application;

import java.time.Clock;
import java.time.Instant;
import kr.moondeuk.api.league.domain.LeagueStatus;
import kr.moondeuk.api.league.repository.LeagueRepository;
import kr.moondeuk.api.review.generation.application.QuizGenerationHook;
import kr.moondeuk.api.review.quiz.domain.QuizFolderPurpose;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사용자 리그의 생성 잡 결과 반영(리그 v3). 잡 ID(league.generation_job_id)로 리그를 찾는다 — 리그가 없는 잡은 무시.
 * 성공: 아직 준비 중이면 READY. 이미 취소됐거나 시작 시각이 지났으면 CANCELED 로 확정하고 폴더를 일반 문제집으로 돌려준다.
 * 실패: CANCELED(크레딧 환불은 생성 정산이 이미 했다).
 */
@Component
public class LeagueGenerationHook implements QuizGenerationHook {
    private final LeagueRepository leagueRepository;
    private final LeagueFolderReleaser folderReleaser;
    private final Clock clock;

    public LeagueGenerationHook(LeagueRepository leagueRepository, LeagueFolderReleaser folderReleaser, Clock clock) {
        this.leagueRepository = leagueRepository;
        this.folderReleaser = folderReleaser;
        this.clock = clock;
    }

    // 준비 중인 리그의 잡만 리그 문제집으로 만든다 — 그 사이 취소·시작된 리그면 처음부터 일반 문제집.
    @Override
    public QuizFolderPurpose folderPurpose(String jobId) {
        Instant now = clock.instant();
        return leagueRepository.findByGenerationJobId(jobId)
                .filter(league -> league.statusAt(now) == LeagueStatus.PREPARING)
                .map(league -> QuizFolderPurpose.LEAGUE)
                .orElse(QuizFolderPurpose.NORMAL);
    }

    @Override
    @Transactional
    public void onSucceeded(String jobId, String folderId) {
        leagueRepository.findByGenerationJobId(jobId).ifPresent(league -> {
            boolean ready = league.completePreparation(folderId, clock.instant());
            leagueRepository.save(league);
            if (!ready) {
                folderReleaser.release(folderId);
            }
        });
    }

    @Override
    @Transactional
    public void onFailed(String jobId) {
        leagueRepository.findByGenerationJobId(jobId).ifPresent(league -> {
            league.failPreparation();
            leagueRepository.save(league);
        });
    }
}
