package kr.moondeuk.api.league.application;

import java.time.Clock;
import java.time.Instant;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueAttempt;
import kr.moondeuk.api.league.exception.LeagueNotFoundException;
import kr.moondeuk.api.league.exception.LeagueNotParticipantException;
import kr.moondeuk.api.league.exception.LeagueNotRunningException;
import kr.moondeuk.api.league.exception.LeagueQuizAlreadyAnsweredException;
import kr.moondeuk.api.league.exception.LeagueQuizNotInLeagueException;
import kr.moondeuk.api.league.repository.LeagueAttemptRepository;
import kr.moondeuk.api.league.repository.LeagueAttemptRepository.Progress;
import kr.moondeuk.api.league.repository.LeagueFolderReader;
import kr.moondeuk.api.league.repository.LeagueFolderReader.LeagueQuiz;
import kr.moondeuk.api.league.repository.LeagueParticipantRepository;
import kr.moondeuk.api.league.repository.LeagueRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 리그 채점(리그 v2). 서버가 고른 보기와 정답을 비교하고 league_attempt 에만 기록한다 —
 * review_card·review_log·회독 판정·푸시 재예약은 호출하지 않는다(격리). 풀이 시간은 앱이 보낸 elapsedMs 를 클램프해 저장하고, 제한 시간을 넘긴 풀이는 오답으로 기록한다.
 * 검증 순서: elapsedMs 400 → 리그 404 → 참가자 403 → 진행 중 409 → 폴더 문항 404 → 이미 풀이 409.
 * 중복 풀이는 PK + INSERT IGNORE 가 막으므로(동시 2건도 하나만) 별도 잠금이 없다.
 */
@Service
public class LeagueAnswerService {
    public record AnswerResult(boolean correct, String answer, Progress progress) {
    }

    private final LeagueRepository leagueRepository;
    private final LeagueParticipantRepository participantRepository;
    private final LeagueAttemptRepository attemptRepository;
    private final LeagueFolderReader folderReader;
    private final Clock clock;

    public LeagueAnswerService(LeagueRepository leagueRepository, LeagueParticipantRepository participantRepository,
                               LeagueAttemptRepository attemptRepository, LeagueFolderReader folderReader, Clock clock) {
        this.leagueRepository = leagueRepository;
        this.participantRepository = participantRepository;
        this.attemptRepository = attemptRepository;
        this.folderReader = folderReader;
        this.clock = clock;
    }

    @Transactional
    public AnswerResult answer(String leagueId, String memberId, String quizId, String selectedChoice, Long elapsedMs) {
        LeagueAttempt.clampElapsed(elapsedMs); // 잘못된 요청(null·음수)은 다른 검사보다 먼저 400
        League league = leagueRepository.findById(leagueId).orElseThrow(() -> new LeagueNotFoundException(leagueId));
        if (participantRepository.find(leagueId, memberId).isEmpty()) {
            throw new LeagueNotParticipantException(leagueId);
        }
        Instant now = clock.instant();
        if (!league.isRunningAt(now)) {
            throw new LeagueNotRunningException(leagueId);
        }
        LeagueQuiz quiz = folderReader.find(league.getFolderId())
                .filter(LeagueFolderReader.LeagueFolder::active)
                .flatMap(f -> f.activeQuizzes().stream().filter(q -> q.quizId().equals(quizId)).findFirst())
                .orElseThrow(() -> new LeagueQuizNotInLeagueException(quizId));
        LeagueAttempt attempt = LeagueAttempt.record(leagueId, memberId, quizId, selectedChoice,
                quiz.isCorrect(selectedChoice), elapsedMs, now);
        if (!attemptRepository.insert(attempt)) {
            throw new LeagueQuizAlreadyAnsweredException(quizId);
        }
        return new AnswerResult(attempt.isCorrect(), quiz.answer(), attemptRepository.progress(leagueId, memberId));
    }
}
