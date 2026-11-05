package kr.moondeuk.api.league.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueAttempt;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueParticipant;
import kr.moondeuk.api.league.domain.LeagueRanking.ParticipantStats;
import kr.moondeuk.api.league.repository.LeagueAttemptRepository.Progress;
import kr.moondeuk.api.member.domain.Email;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

// 리그 v2: league_attempt(PK 로 한 번만 — INSERT IGNORE·푼 문항 집합·내 진행·참가자별 집계)를 V24 스키마에 고정한다.
class LeagueAttemptPersistenceTest extends AbstractPersistenceTest {

    static final LocalDate TODAY = LocalDate.of(2026, 10, 26);
    static final Instant NOW = League.startOf(TODAY).plusSeconds(3600);

    @Autowired
    LeagueRepository leagueRepository;
    @Autowired
    LeagueParticipantRepository participantRepository;
    @Autowired
    LeagueAttemptRepository attemptRepository;
    @Autowired
    QuizFolderRepository quizFolderRepository;
    @Autowired
    MemberRepository memberRepository;
    @Autowired
    TestEntityManager em;

    League league;
    QuizFolder folder;
    List<String> quizIds;
    String m1;
    String m2;

    @BeforeEach
    void setUp() {
        league = League.reconstitute(UUID.randomUUID().toString(), "리그", "folder", "admin", LeagueJoinMode.PUBLIC,
                League.startOf(TODAY.minusDays(1)), League.endOf(TODAY.plusDays(5)), NOW);
        leagueRepository.save(league);
        List<QuizCommand> commands = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            commands.add(new QuizCommand("q" + i, "a" + i, List.of("a" + i, "b" + i, "c" + i, "d" + i)));
        }
        folder = QuizFolder.create("owner", SourceType.FILE, "file-1", "운영 폴더", commands).folder();
        quizFolderRepository.save(folder);
        quizIds = folder.getQuizzes().stream().map(Quiz::getId).toList();
        m1 = member("m1");
        m2 = member("m2");
        participantRepository.save(LeagueParticipant.join(league.getId(), m1, "하나", NOW));
        participantRepository.save(LeagueParticipant.join(league.getId(), m2, "둘", NOW.plusSeconds(1)));
        em.flush();
    }

    private String member(String subject) {
        Member member = memberRepository.save(Member.register(LoginProvider.GOOGLE, subject + "-" + UUID.randomUUID(),
                new Email(subject + "@example.com")));
        return member.getMemberId();
    }

    private LeagueAttempt attempt(String memberId, String quizId, boolean correct, long elapsedMs) {
        return LeagueAttempt.record(league.getId(), memberId, quizId, correct ? "a" : "b", correct, elapsedMs, NOW);
    }

    private ParticipantStats statsOf(String memberId) {
        return attemptRepository.stats(league.getId()).stream()
                .filter(s -> s.memberId().equals(memberId)).findFirst().orElseThrow();
    }

    @Nested
    class 기록 {
        @Test
        void insert_는_첫_번째만_참이고_두_번째는_무시된다() {
            // given
            LeagueAttempt first = attempt(m1, quizIds.get(0), false, 3_000);

            // when
            boolean inserted = attemptRepository.insert(first);
            boolean again = attemptRepository.insert(attempt(m1, quizIds.get(0), true, 1_000));
            em.clear();

            // then — 처음 기록이 남고(오답·3초) 두 번째는 버려진다
            assertThat(inserted).isTrue();
            assertThat(again).isFalse();
            Progress progress = attemptRepository.progress(league.getId(), m1);
            assertThat(progress.solved()).isEqualTo(1);
            assertThat(progress.correct()).isZero();
            assertThat(progress.totalElapsedMs()).isEqualTo(3_000);
        }

        @Test
        void 푼_문항_집합과_내_진행을_돌려준다_다른_참가자_리그는_섞이지_않는다() {
            // given — m1: 2문항(정답 1·오답 1, 3초+5초), m2: 1문항 정답
            attemptRepository.insert(attempt(m1, quizIds.get(0), true, 3_000));
            attemptRepository.insert(attempt(m1, quizIds.get(1), false, 5_000));
            attemptRepository.insert(attempt(m2, quizIds.get(0), true, 500));
            em.clear();

            // when
            Progress mine = attemptRepository.progress(league.getId(), m1);
            Progress idle = attemptRepository.progress(league.getId(), "ghost");

            // then
            assertThat(attemptRepository.findAttemptedQuizIds(league.getId(), m1))
                    .containsExactlyInAnyOrder(quizIds.get(0), quizIds.get(1));
            assertThat(attemptRepository.findAttemptedQuizIds(league.getId(), m2)).containsExactly(quizIds.get(0));
            assertThat(mine.solved()).isEqualTo(2);
            assertThat(mine.correct()).isEqualTo(1);
            assertThat(mine.totalElapsedMs()).isEqualTo(8_000);
            assertThat(idle).isEqualTo(Progress.EMPTY);
        }

        @Test
        void 모르겠어요_null_보기도_저장된다() {
            // given
            LeagueAttempt dontKnow = LeagueAttempt.record(league.getId(), m1, quizIds.get(0), null, false, 0L, NOW);

            // when
            boolean inserted = attemptRepository.insert(dontKnow);
            em.clear();

            // then
            assertThat(inserted).isTrue();
            assertThat(attemptRepository.findAttemptedQuizIds(league.getId(), m1)).containsExactly(quizIds.get(0));
        }
    }

    @Nested
    class 집계 {
        @Test
        void stats_는_참가자마다_맞힌_수_푼_수_총_시간을_참가순으로_돌려준다() {
            // given — m1: 3문항(정답 2), m2: 기록 없음
            attemptRepository.insert(attempt(m1, quizIds.get(0), true, 3_000));
            attemptRepository.insert(attempt(m1, quizIds.get(1), true, 4_000));
            attemptRepository.insert(attempt(m1, quizIds.get(2), false, 10_000));
            em.clear();

            // when
            List<ParticipantStats> stats = attemptRepository.stats(league.getId());

            // then
            assertThat(stats).extracting(ParticipantStats::memberId).containsExactly(m1, m2);
            ParticipantStats one = stats.get(0);
            assertThat(one.nickname()).isEqualTo("하나");
            assertThat(one.joinedAt()).isEqualTo(NOW);
            assertThat(one.correct()).isEqualTo(2);
            assertThat(one.solved()).isEqualTo(3);
            assertThat(one.totalElapsedMs()).isEqualTo(17_000);
            ParticipantStats two = stats.get(1);
            assertThat(two.correct()).isZero();
            assertThat(two.solved()).isZero();
            assertThat(two.totalElapsedMs()).isZero();
        }

        @Test
        void stats_는_탈퇴_회원을_뺀다() {
            // given
            Member withdrawn = memberRepository.findById(m2).orElseThrow();
            withdrawn.withdraw();
            memberRepository.save(withdrawn);
            em.flush();

            // when
            List<ParticipantStats> stats = attemptRepository.stats(league.getId());

            // then
            assertThat(stats).extracting(ParticipantStats::memberId).containsExactly(m1);
        }

        @Test
        void stats_와_progress_는_삭제된_퀴즈_기록을_세지_않는다() {
            // given — 2문항 정답 뒤 운영진이 1문항 삭제
            attemptRepository.insert(attempt(m1, quizIds.get(0), true, 1_000));
            attemptRepository.insert(attempt(m1, quizIds.get(1), true, 2_000));
            folder.removeQuiz(quizIds.get(1));
            quizFolderRepository.save(folder);
            em.flush();
            em.clear();

            // when
            ParticipantStats stats = statsOf(m1);
            Progress progress = attemptRepository.progress(league.getId(), m1);

            // then — 남은 문제 계산에 쓰는 푼 문항 집합은 원본 그대로
            assertThat(stats.correct()).isEqualTo(1);
            assertThat(stats.solved()).isEqualTo(1);
            assertThat(stats.totalElapsedMs()).isEqualTo(1_000);
            assertThat(progress.solved()).isEqualTo(1);
            assertThat(progress.totalElapsedMs()).isEqualTo(1_000);
            assertThat(attemptRepository.findAttemptedQuizIds(league.getId(), m1)).hasSize(2);
        }

        @Test
        void stats_는_비활성_폴더_기록을_세지_않는다() {
            // given
            attemptRepository.insert(attempt(m1, quizIds.get(0), true, 1_000));
            folder.deactivate();
            quizFolderRepository.save(folder);
            em.flush();
            em.clear();

            // when
            ParticipantStats stats = statsOf(m1);

            // then
            assertThat(stats.solved()).isZero();
            assertThat(stats.correct()).isZero();
        }
    }
}
