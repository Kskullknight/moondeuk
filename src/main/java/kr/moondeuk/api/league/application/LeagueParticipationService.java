package kr.moondeuk.api.league.application;

import java.time.Clock;
import java.time.Instant;
import kr.moondeuk.api.league.domain.InviteCodeGenerator;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueParticipant;
import kr.moondeuk.api.league.domain.LeagueStatus;
import kr.moondeuk.api.league.exception.LeagueAlreadyEndedException;
import kr.moondeuk.api.league.exception.LeagueAlreadyJoinedException;
import kr.moondeuk.api.league.exception.LeagueAlreadySolvedException;
import kr.moondeuk.api.league.exception.LeagueAlreadyStartedException;
import kr.moondeuk.api.league.exception.LeagueCreatorCannotLeaveException;
import kr.moondeuk.api.league.exception.LeagueInviteNotFoundException;
import kr.moondeuk.api.league.exception.LeagueNicknameTakenException;
import kr.moondeuk.api.league.exception.LeagueNotFoundException;
import kr.moondeuk.api.league.exception.LeagueNotParticipantException;
import kr.moondeuk.api.league.repository.LeagueAttemptRepository;
import kr.moondeuk.api.league.repository.LeagueParticipantRepository;
import kr.moondeuk.api.league.repository.LeagueRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 리그 참가: 시작 전(PREPARING·UPCOMING)에만 — 사용자 리그는 진행 중(RUNNING)에도(v3.1, League.isJoinableStatusAt). 리그용 닉네임은 리그 내 유일. 시작과 함께 폴더 전체 문제가 열린다(하루 배정 없음).
// CODE 리그는 초대 코드로만 참가한다 — id 로 오면 없는 리그처럼 404(리그 v3). 취소된 리그도 404.
@Service
public class LeagueParticipationService {
    public record JoinResult(String leagueId, String nickname) {
    }

    private final LeagueRepository leagueRepository;
    private final LeagueParticipantRepository participantRepository;
    private final LeagueAttemptRepository attemptRepository;
    private final Clock clock;

    public LeagueParticipationService(LeagueRepository leagueRepository, LeagueParticipantRepository participantRepository,
                                      LeagueAttemptRepository attemptRepository, Clock clock) {
        this.leagueRepository = leagueRepository;
        this.participantRepository = participantRepository;
        this.attemptRepository = attemptRepository;
        this.clock = clock;
    }

    @Transactional
    public JoinResult join(String leagueId, String memberId, String nickname) {
        Instant now = clock.instant();
        League league = leagueRepository.findById(leagueId)
                .filter(l -> l.getJoinMode() == LeagueJoinMode.PUBLIC && l.statusAt(now) != LeagueStatus.CANCELED)
                .orElseThrow(() -> new LeagueNotFoundException(leagueId));
        return joinLeague(league, memberId, nickname, now);
    }

    // 초대 코드(대소문자 무시)로 참가. 없는 코드·취소·종료 리그 → 404 LEAGUE_INVITE_NOT_FOUND, 그 뒤는 id 참가와 같은 규칙.
    @Transactional
    public JoinResult joinByCode(String code, String memberId, String nickname) {
        Instant now = clock.instant();
        League league = findInvited(leagueRepository, code, now);
        return joinLeague(league, memberId, nickname, now);
    }

    // 리그 나가기: 시작 전·진행 중에, 한 문제도 안 푼 참가자만. 참가 행만 지우므로 참가할 수 있는 상태면 다시 참가할 수 있다.
    // 검증 순서: 없는·취소 리그 404 → 미참가 403 → 개설자 409 → 종료 409 → 푼 기록 409. 참가 행을 잠가 같은 회원의 동시 나가기를 직렬화한다.
    @Transactional
    public void leave(String leagueId, String memberId) {
        Instant now = clock.instant();
        League league = leagueRepository.findById(leagueId)
                .filter(l -> l.statusAt(now) != LeagueStatus.CANCELED)
                .orElseThrow(() -> new LeagueNotFoundException(leagueId));
        if (participantRepository.findForUpdate(leagueId, memberId).isEmpty()) {
            throw new LeagueNotParticipantException(leagueId);
        }
        if (league.isCreatedBy(memberId)) {
            throw new LeagueCreatorCannotLeaveException(leagueId);
        }
        if (league.statusAt(now) == LeagueStatus.ENDED) {
            throw new LeagueAlreadyEndedException(leagueId);
        }
        if (!attemptRepository.findAttemptedQuizIds(leagueId, memberId).isEmpty()) {
            throw new LeagueAlreadySolvedException(leagueId);
        }
        participantRepository.delete(leagueId, memberId);
    }

    static League findInvited(LeagueRepository leagueRepository, String code, Instant now) {
        String normalized = InviteCodeGenerator.normalize(code);
        return leagueRepository.findByInviteCode(normalized)
                .filter(l -> {
                    LeagueStatus status = l.statusAt(now);
                    return status != LeagueStatus.CANCELED && status != LeagueStatus.ENDED;
                })
                .orElseThrow(() -> new LeagueInviteNotFoundException(normalized));
    }

    private JoinResult joinLeague(League league, String memberId, String nickname, Instant now) {
        if (!league.isJoinableStatusAt(now)) {
            throw new LeagueAlreadyStartedException(league.getId());
        }
        if (participantRepository.find(league.getId(), memberId).isPresent()) {
            throw new LeagueAlreadyJoinedException(league.getId());
        }
        LeagueParticipant participant = LeagueParticipant.join(league.getId(), memberId, nickname, now);
        if (participantRepository.existsByNickname(league.getId(), participant.getNickname())) {
            throw new LeagueNicknameTakenException(participant.getNickname());
        }
        participantRepository.save(participant);
        return new JoinResult(league.getId(), participant.getNickname());
    }
}
