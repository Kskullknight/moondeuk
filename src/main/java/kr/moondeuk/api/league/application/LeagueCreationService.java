package kr.moondeuk.api.league.application;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import kr.moondeuk.api.league.domain.InviteCodeGenerator;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueParticipant;
import kr.moondeuk.api.league.domain.MemberLeagueRules;
import kr.moondeuk.api.league.exception.LeagueFolderTooSmallException;
import kr.moondeuk.api.league.exception.LeagueNotFoundException;
import kr.moondeuk.api.league.repository.LeagueParticipantRepository;
import kr.moondeuk.api.league.repository.LeagueRepository;
import kr.moondeuk.api.review.generation.application.ReviewService;
import kr.moondeuk.api.review.generation.application.dto.FolderPlan;
import kr.moondeuk.api.review.generation.application.dto.StartedJob;
import kr.moondeuk.api.review.generation.domain.GenerationSource;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 사용자 리그 개설·취소(리그 v3). 개설 = 생성 시작: 평소 생성과 같은 경로(ReviewService.startGeneration — 소유 검사·
 * 공정 사용·과금·정산)로 폴더 하나를 만들고, 잡이 발사되기 전에 리그(PREPARING)와 개설자 참가 행을 남긴다.
 * 생성 결과는 LeagueGenerationHook 이 반영한다. 트랜잭션을 걸지 않는다 — startGeneration 이 단계별 즉시 커밋을 전제한다.
 * 기존 문제집(folderId)으로 열면 생성 없이 내 폴더를 리그 문제집으로 복사해 곧바로 READY — 이 경로만 한 트랜잭션(TransactionTemplate).
 */
@Service
public class LeagueCreationService {
    // startNow 면 startsAt 은 무시한다(리그 v3.1 바로 시작). folderId 가 있으면 기존 문제집 복사(fileIds·source 무시).
    public record CreateCommand(String title, boolean startNow, Instant startsAt, Instant endsAt,
                                LeagueJoinMode joinMode, String nickname, List<String> fileIds, GenerationSource source,
                                String folderId) {
    }

    // 기존 문제집으로 열 때 활성 문항 최소 수 — 빈 리그만 막는다(사용자 리그는 그 외 최소 수가 없다)
    public static final int FOLDER_MIN_QUIZ_COUNT = 1;

    // jobId 는 기존 문제집으로 열면 null(생성 잡 없음)
    public record Created(String leagueId, String jobId, String inviteCode) {
    }

    private final LeagueRepository leagueRepository;
    private final LeagueParticipantRepository participantRepository;
    private final ReviewService reviewService;
    private final LeagueFolderReleaser folderReleaser;
    private final QuizFolderRepository quizFolderRepository;
    private final LeagueFolderCopier folderCopier;
    private final TransactionTemplate transaction;
    private final MemberLeagueRules rules;
    private final InviteCodeGenerator inviteCodes = new InviteCodeGenerator(new SecureRandom());
    private final Clock clock;

    public LeagueCreationService(LeagueRepository leagueRepository, LeagueParticipantRepository participantRepository,
                                 ReviewService reviewService, LeagueFolderReleaser folderReleaser,
                                 QuizFolderRepository quizFolderRepository, LeagueFolderCopier folderCopier,
                                 PlatformTransactionManager transactionManager, Clock clock,
                                 @Value("${app.league.member.start-max-days}") int startMaxDays,
                                 @Value("${app.league.member.max-days}") int maxDays,
                                 @Value("${app.league.member.min-duration-minutes}") int minDurationMinutes,
                                 @Value("${app.league.member.max-active}") int maxActive) {
        this.leagueRepository = leagueRepository;
        this.participantRepository = participantRepository;
        this.reviewService = reviewService;
        this.folderReleaser = folderReleaser;
        this.quizFolderRepository = quizFolderRepository;
        this.folderCopier = folderCopier;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.rules = new MemberLeagueRules(startMaxDays, maxDays, minDurationMinutes, maxActive);
    }

    // 검증 순서: 제목 400 → 기간 400 → 닉네임 400 → 참가 방식 400 → 동시 개설 409
    // → 기존 문제집이면 폴더(404 없음/삭제/리그 문제집 · 403 남의 것 · 409 생성 중 · 400 빈 폴더), 아니면 생성 경로(소유·공정 사용·크레딧 등 기존 코드)
    public Created create(String memberId, CreateCommand command) {
        Instant now = clock.instant();
        String title = League.validTitle(command.title());
        MemberLeagueRules.Period period = rules.validatePeriod(command.startNow(), command.startsAt(), command.endsAt(), now);
        LeagueParticipant.join("pending", memberId, command.nickname(), now); // 닉네임 형식만 먼저 검사
        if (command.joinMode() == null) {
            throw new IllegalArgumentException("joinMode 는 PUBLIC 또는 CODE 여야 합니다.");
        }
        rules.checkActiveLimit(leagueRepository.findOpenByCreator(memberId, now), now);

        String leagueId = UUID.randomUUID().toString();
        // 공개·코드 모두 초대 코드를 발급한다 — 공개 리그 참가자도 친구를 코드로 부를 수 있게(공개 리그는 목록·id 참가도 그대로)
        String inviteCode = inviteCodes.issue(leagueRepository::existsByInviteCode);
        if (command.folderId() != null) {
            return openFromFolder(memberId, command, title, period, inviteCode, leagueId, now);
        }
        FolderPlan plan = new FolderPlan(title, command.fileIds(),
                command.source() == null ? GenerationSource.FILE : command.source());
        List<StartedJob> started = reviewService.startGeneration(memberId, List.of(plan), jobs -> {
            League league = League.createByMember(leagueId, title, memberId, command.joinMode(), inviteCode,
                    command.startNow(), period.startsAt(), period.endsAt(), jobs.getFirst().jobId(), now);
            leagueRepository.save(league);
            // 개설자는 개설 요청의 닉네임으로 자동 첫 참가자(혼자여도 진행)
            participantRepository.save(LeagueParticipant.join(leagueId, memberId, command.nickname(), now));
        });
        return new Created(leagueId, started.getFirst().jobId(), inviteCode);
    }

    // 내 일반 문제집(삭제·리그 문제집 제외)을 리그 문제집으로 복사해 READY 리그로 연다. 크레딧·공정 사용 없음.
    private Created openFromFolder(String memberId, CreateCommand command, String title, MemberLeagueRules.Period period,
                                   String inviteCode, String leagueId, Instant now) {
        QuizFolder source = quizFolderRepository.findById(command.folderId())
                .orElseThrow(() -> new QuizFolderNotFoundException(command.folderId()));
        if (!source.isOwnedBy(memberId)) {
            throw new QuizFolderAccessDeniedException();
        }
        // 생성 중 폴더(DEV-694)는 그 순간의 문항만 복사돼 이후 문항이 사본에 반영되지 않는다(DEV-705) —
        // 편집과 같은 409 FOLDER_GENERATING. 빈 폴더 400 보다 먼저: 문항이 아직 없어도 "곧 생긴다"가 맞는 안내다.
        source.requireNotGenerating();
        long active = source.getQuizzes().stream().filter(Quiz::isActive).count();
        if (active < FOLDER_MIN_QUIZ_COUNT) {
            throw new LeagueFolderTooSmallException(FOLDER_MIN_QUIZ_COUNT, (int) active);
        }
        transaction.executeWithoutResult(status -> {
            String folderId = folderCopier.copyAsLeagueFolder(source.getId(), memberId, title);
            leagueRepository.save(League.createFromFolder(leagueId, title, memberId, command.joinMode(), inviteCode,
                    command.startNow(), period.startsAt(), period.endsAt(), folderId, now));
            participantRepository.save(LeagueParticipant.join(leagueId, memberId, command.nickname(), now));
        });
        return new Created(leagueId, null, inviteCode);
    }

    // 개설자만(403), 시작 전(PREPARING·UPCOMING)만(그 외 409 LEAGUE_ALREADY_STARTED, 이미 취소면 그대로).
    // 생성이 끝나 리그 문제집이 있으면 일반 문제집으로 돌려준다. 기존 문제집으로 연 리그면 사본을 지운다(원본은 그대로 내 문제집).
    @Transactional
    public void cancel(String leagueId, String memberId) {
        League league = leagueRepository.findById(leagueId).orElseThrow(() -> new LeagueNotFoundException(leagueId));
        league.cancelBy(memberId, clock.instant());
        leagueRepository.save(league);
        if (league.getFolderId() == null) {
            return;
        }
        if (league.isOpenedFromFolder()) {
            quizFolderRepository.findIncludingLeagueById(league.getFolderId()).ifPresent(quizFolderRepository::delete);
        } else {
            folderReleaser.release(league.getFolderId());
        }
    }
}
