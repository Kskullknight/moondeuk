package kr.moondeuk.api.league.application;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueStatus;
import kr.moondeuk.api.league.exception.LeagueCreatorOwnsOriginalException;
import kr.moondeuk.api.league.exception.LeagueImportExpiredException;
import kr.moondeuk.api.league.exception.LeagueNotEndedException;
import kr.moondeuk.api.league.exception.LeagueNotFoundException;
import kr.moondeuk.api.league.exception.LeagueNotParticipantException;
import kr.moondeuk.api.league.repository.LeagueImportRepository;
import kr.moondeuk.api.league.repository.LeagueParticipantRepository;
import kr.moondeuk.api.league.repository.LeagueRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 퀴즈 가져가기(리그 v3): 참가자(개설자 포함)가 끝난 리그의 문제집을 종료 후 importDays 안에 자기 일반 문제집으로 복사한다.
 * 운영 리그에도 적용. 멱등 — 이미 가져간 폴더가 살아 있으면 그 id(created=false), 지웠다면 새로 복사(created=true).
 * 검증 순서: 리그 404 → 참가자 403 → 원본 소유자(기존 문제집으로 연 리그의 개설자) 409 LEAGUE_CREATOR_OWNS_ORIGINAL
 * → 종료 409 LEAGUE_NOT_ENDED → 기간 409 LEAGUE_IMPORT_EXPIRED.
 * 같은 회원의 동시 요청은 참가자 행 잠금으로 한 줄로 세운다(복사본이 두 벌 생기지 않게).
 */
@Service
public class LeagueImportService {
    public record ImportResult(String folderId, boolean created) {
    }

    private final LeagueRepository leagueRepository;
    private final LeagueParticipantRepository participantRepository;
    private final LeagueImportRepository importRepository;
    private final QuizFolderRepository quizFolderRepository;
    private final LeagueFolderCopier copier;
    private final int importDays;
    private final Clock clock;

    public LeagueImportService(LeagueRepository leagueRepository, LeagueParticipantRepository participantRepository,
                               LeagueImportRepository importRepository, QuizFolderRepository quizFolderRepository,
                               LeagueFolderCopier copier, @Value("${app.league.import-days}") int importDays,
                               Clock clock) {
        this.leagueRepository = leagueRepository;
        this.participantRepository = participantRepository;
        this.importRepository = importRepository;
        this.quizFolderRepository = quizFolderRepository;
        this.copier = copier;
        this.importDays = importDays;
        this.clock = clock;
    }

    @Transactional
    public ImportResult importQuizzes(String leagueId, String memberId) {
        League league = leagueRepository.findById(leagueId).orElseThrow(() -> new LeagueNotFoundException(leagueId));
        if (participantRepository.findForUpdate(leagueId, memberId).isEmpty()) {
            throw new LeagueNotParticipantException(leagueId);
        }
        if (league.ownsOriginalFolder(memberId)) {
            throw new LeagueCreatorOwnsOriginalException(leagueId);
        }
        Instant now = clock.instant();
        if (league.statusAt(now) != LeagueStatus.ENDED) {
            throw new LeagueNotEndedException(leagueId);
        }
        if (!now.isBefore(league.importDeadline(importDays))) {
            throw new LeagueImportExpiredException(leagueId);
        }
        Optional<String> existing = importRepository.findFolderId(leagueId, memberId)
                .filter(folderId -> quizFolderRepository.findById(folderId).isPresent());
        if (existing.isPresent()) {
            return new ImportResult(existing.get(), false);
        }
        String folderId = copier.copy(league.getFolderId(), memberId, league.getTitle());
        importRepository.upsert(leagueId, memberId, folderId, now);
        return new ImportResult(folderId, true);
    }
}
