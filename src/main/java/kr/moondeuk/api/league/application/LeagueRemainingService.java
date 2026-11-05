package kr.moondeuk.api.league.application;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import kr.moondeuk.api.league.application.dto.LeagueRemaining;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.exception.LeagueNotFoundException;
import kr.moondeuk.api.league.exception.LeagueNotParticipantException;
import kr.moondeuk.api.league.repository.LeagueAttemptRepository;
import kr.moondeuk.api.league.repository.LeagueAttemptRepository.Progress;
import kr.moondeuk.api.league.repository.LeagueFolderReader;
import kr.moondeuk.api.league.repository.LeagueFolderReader.LeagueFolder;
import kr.moondeuk.api.league.repository.LeagueFolderReader.LeagueQuiz;
import kr.moondeuk.api.league.repository.LeagueParticipantRepository;
import kr.moondeuk.api.league.repository.LeagueRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 남은 문제(리그 v2): 참가자가 아직 안 푼 폴더 활성 문항을 폴더 순서로 — 하루 배정 없이 리그 기간 내 전체가 열린다.
// 앱 리그 세션 진입 시 1회 조회. RUNNING 이 아니면 빈 목록(200)이되 진행 수치는 그대로.
@Service
public class LeagueRemainingService {
    private final LeagueRepository leagueRepository;
    private final LeagueParticipantRepository participantRepository;
    private final LeagueAttemptRepository attemptRepository;
    private final LeagueFolderReader folderReader;
    private final Clock clock;

    public LeagueRemainingService(LeagueRepository leagueRepository, LeagueParticipantRepository participantRepository,
                                  LeagueAttemptRepository attemptRepository, LeagueFolderReader folderReader, Clock clock) {
        this.leagueRepository = leagueRepository;
        this.participantRepository = participantRepository;
        this.attemptRepository = attemptRepository;
        this.folderReader = folderReader;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public LeagueRemaining remaining(String leagueId, String memberId) {
        League league = leagueRepository.findById(leagueId).orElseThrow(() -> new LeagueNotFoundException(leagueId));
        if (participantRepository.find(leagueId, memberId).isEmpty()) {
            throw new LeagueNotParticipantException(leagueId);
        }
        Optional<LeagueFolder> folder = folderReader.find(league.getFolderId());
        int total = folder.map(LeagueFolder::quizCount).orElse(0);
        Progress progress = attemptRepository.progress(leagueId, memberId);
        List<LeagueQuiz> quizzes = List.of();
        if (league.isRunningAt(clock.instant()) && total > 0) {
            Set<String> attempted = attemptRepository.findAttemptedQuizIds(leagueId, memberId);
            quizzes = folder.orElseThrow().activeQuizzes().stream().filter(q -> !attempted.contains(q.quizId())).toList();
        }
        return new LeagueRemaining(leagueId, league.getTitle(), total, progress.solved(), progress.correct(),
                progress.totalElapsedMs(), quizzes);
    }
}
