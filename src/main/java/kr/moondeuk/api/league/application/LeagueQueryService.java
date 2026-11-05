package kr.moondeuk.api.league.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import kr.moondeuk.api.league.application.dto.LeagueDetail;
import kr.moondeuk.api.league.application.dto.LeagueSummary;
import kr.moondeuk.api.league.application.dto.RankingView;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueParticipant;
import kr.moondeuk.api.league.domain.LeagueRanking;
import kr.moondeuk.api.league.domain.LeagueRanking.Entry;
import kr.moondeuk.api.league.domain.LeagueStatus;
import kr.moondeuk.api.league.exception.LeagueNotFoundException;
import kr.moondeuk.api.league.repository.LeagueAttemptRepository;
import kr.moondeuk.api.league.repository.LeagueFolderReader;
import kr.moondeuk.api.league.repository.LeagueFolderReader.LeagueFolder;
import kr.moondeuk.api.league.repository.LeagueImportRepository;
import kr.moondeuk.api.league.repository.LeagueParticipantRepository;
import kr.moondeuk.api.league.repository.LeagueRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 리그 조회(리그 v2·v3): 목록·상세·순위·초대 미리보기. 순위는 저장하지 않고 조회 시 집계한다 — 실시간, 하루 경계 없음.
@Service
public class LeagueQueryService {
    // 순위 집계 결과 + 분모. participantCount 는 집계 행 수(탈퇴 회원 제외).
    record Ranked(int totalQuizzes, List<Entry> entries, Optional<LeagueFolder> folder) {
        Optional<Entry> of(String memberId) {
            return entries.stream().filter(e -> e.memberId().equals(memberId)).findFirst();
        }
    }

    private final LeagueRepository leagueRepository;
    private final LeagueParticipantRepository participantRepository;
    private final LeagueAttemptRepository attemptRepository;
    private final LeagueFolderReader folderReader;
    private final LeagueImportRepository importRepository;
    private final QuizFolderRepository quizFolderRepository;
    private final int importDays;
    private final Clock clock;

    public LeagueQueryService(LeagueRepository leagueRepository, LeagueParticipantRepository participantRepository,
                              LeagueAttemptRepository attemptRepository, LeagueFolderReader folderReader,
                              LeagueImportRepository importRepository, QuizFolderRepository quizFolderRepository,
                              @Value("${app.league.import-days}") int importDays, Clock clock) {
        this.leagueRepository = leagueRepository;
        this.participantRepository = participantRepository;
        this.attemptRepository = attemptRepository;
        this.folderReader = folderReader;
        this.importRepository = importRepository;
        this.quizFolderRepository = quizFolderRepository;
        this.importDays = importDays;
        this.clock = clock;
    }

    // 노출 규칙(League.isListedFor) — 종료 리그는 가져가기 기간(종료 후 importDays) 안의 참가 리그만. 시작 오름차순.
    @Transactional(readOnly = true)
    public List<LeagueSummary> list(String memberId) {
        Instant now = clock.instant();
        return leagueRepository.findListable(now.minus(Duration.ofDays(importDays))).stream()
                .filter(l -> l.isListedFor(memberId, participantRepository.find(l.getId(), memberId).isPresent(), now))
                .map(l -> summary(l, memberId, now, rank(l)))
                .toList();
    }

    @Transactional(readOnly = true)
    public LeagueDetail detail(String leagueId, String memberId) {
        Instant now = clock.instant();
        League league = findVisible(leagueId, memberId, now);
        Ranked ranked = rank(league);
        Entry winner = winner(league.statusAt(now), ranked.entries());
        String folderName = ranked.folder().map(LeagueFolder::name).orElse(null);
        return new LeagueDetail(summary(league, memberId, now, ranked), folderName, ranked.of(memberId).orElse(null), winner);
    }

    // 초대 미리보기(참가 전) — 없는 코드·취소·종료 리그는 404 LEAGUE_INVITE_NOT_FOUND. 진행 중 사용자 리그도 미리보기(v3.1)
    @Transactional(readOnly = true)
    public LeagueSummary invite(String code, String memberId) {
        Instant now = clock.instant();
        League league = LeagueParticipationService.findInvited(leagueRepository, code, now);
        return summary(league, memberId, now, rank(league));
    }

    private static final int PREVIEW_NICKNAMES = 3;

    // 순위표: 참가자가 아니어도 조회 가능(me=null). 우승자는 종료 후에만.
    @Transactional(readOnly = true)
    public RankingView ranking(String leagueId, String memberId) {
        Instant now = clock.instant();
        League league = findVisible(leagueId, memberId, now);
        LeagueStatus status = league.statusAt(now);
        Ranked ranked = rank(league);
        return new RankingView(status, ranked.totalQuizzes(), ranked.entries().size(), winner(status, ranked.entries()),
                ranked.of(memberId).orElse(null), ranked.entries());
    }

    // 정답률 분모 = 폴더 활성 문항 수(현재). 안 푼 문제는 오답으로 자연히 반영된다. 생성 중(폴더 없음)이면 0.
    private Ranked rank(League league) {
        Optional<LeagueFolder> folder = folderReader.find(league.getFolderId());
        int total = folder.map(LeagueFolder::quizCount).orElse(0);
        return new Ranked(total, LeagueRanking.rank(attemptRepository.stats(league.getId()), total), folder);
    }

    private static Entry winner(LeagueStatus status, List<Entry> entries) {
        return status == LeagueStatus.ENDED ? LeagueRanking.winner(entries).orElse(null) : null;
    }

    // 취소된 리그는 개설자에게만 보인다(그 외 404)
    private League findVisible(String leagueId, String memberId, Instant now) {
        return leagueRepository.findById(leagueId)
                .filter(l -> l.statusAt(now) != LeagueStatus.CANCELED || l.isCreatedBy(memberId))
                .orElseThrow(() -> new LeagueNotFoundException(leagueId));
    }

    // 내 진행·위치는 순위 집계(ranked)에서 그대로 읽는다 — myAccuracy 는 상세의 myRank.accuracy 와 같은 값.
    private LeagueSummary summary(League league, String memberId, Instant now, Ranked ranked) {
        LeagueStatus status = league.statusAt(now);
        Optional<LeagueParticipant> me = participantRepository.find(league.getId(), memberId);
        boolean joined = me.isPresent();
        Optional<Entry> mine = ranked.of(memberId);
        LeagueRanking.MyPosition position = LeagueRanking.position(ranked.entries(), memberId);
        boolean isCreator = league.isCreatedBy(memberId);
        String creatorNickname = league.isOfficial() ? null
                : participantRepository.find(league.getId(), league.getCreatorMemberId())
                        .map(LeagueParticipant::getNickname).orElse(null);
        // 초대 코드는 개설자와 참가자 모두 공유할 수 있다(참가 안 한 사람에겐 숨김). 사용자 리그는 공개·코드 모두 코드가 있다.
        String inviteCode = isCreator || joined ? league.getInviteCode() : null;
        // 가져가기 마감은 가져갈 수 있는 사람(종료 리그 참가자, 원본 소유자 제외)에게만
        boolean endedParticipant = joined && status == LeagueStatus.ENDED && !league.ownsOriginalFolder(memberId);
        Instant importDeadline = endedParticipant ? league.importDeadline(importDays) : null;
        String importedFolderId = joined
                ? importRepository.findFolderId(league.getId(), memberId)
                        .filter(folderId -> quizFolderRepository.findById(folderId).isPresent()).orElse(null)
                : null;
        return new LeagueSummary(league.getId(), league.getTitle(), status, league.confirmedStartsAt(), league.getEndsAt(),
                ranked.totalQuizzes(), ranked.entries().size(), joined, league.isJoinableStatusAt(now) && !joined,
                me.map(LeagueParticipant::getNickname).orElse(null),
                mine.map(Entry::solved).orElse(0L), mine.map(Entry::correct).orElse(0L),
                mine.map(Entry::totalElapsedMs).orElse(0L), position.myAccuracy(), position.myTopPercent(),
                league.isOfficial(), league.getJoinMode(), creatorNickname, isCreator, inviteCode,
                league.isImportableBy(memberId, joined, now, importDays), importDeadline, importedFolderId, league.isStartNow(),
                ranked.entries().stream().limit(PREVIEW_NICKNAMES).map(Entry::nickname).toList());
    }
}
