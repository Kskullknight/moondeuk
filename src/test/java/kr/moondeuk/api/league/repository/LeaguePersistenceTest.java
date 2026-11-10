package kr.moondeuk.api.league.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueAttempt;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueLifecycle;
import kr.moondeuk.api.league.domain.LeagueParticipant;
import kr.moondeuk.api.league.domain.LeagueStatus;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

// DEV-668: league·league_participant·league_import 가 V24·V25 스키마와 맞는지, 상태별 조회·닉네임 유니크·삭제 전파(참가자·풀이 기록)를 고정한다.
class LeaguePersistenceTest extends AbstractPersistenceTest {

    // 2026-10-23 12:00 KST
    static final Instant NOW = Instant.parse("2026-10-23T03:00:00Z");

    @Autowired
    LeagueRepository leagueRepository;
    @Autowired
    LeagueParticipantRepository participantRepository;
    @Autowired
    LeagueAttemptRepository attemptRepository;
    @Autowired
    LeagueImportRepository importRepository;
    @Autowired
    TestEntityManager em;

    private League memberLeague(String creator, LeagueJoinMode mode, String inviteCode) {
        return League.createByMember(UUID.randomUUID().toString(), "사용자 리그", creator, mode, inviteCode, false,
                League.startOf(LocalDate.of(2026, 10, 25)), League.endOf(LocalDate.of(2026, 10, 27)),
                UUID.randomUUID().toString(), NOW);
    }

    private static String code() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
    }

    @Nested
    class 사용자_리그 {
        @Test
        void lifecycle_잡_초대_코드_official_이_보존되고_폴더는_비어_있다() {
            // given
            String inviteCode = code();
            League league = memberLeague(UUID.randomUUID().toString(), LeagueJoinMode.CODE, inviteCode);
            leagueRepository.save(league);
            em.flush();
            em.clear();

            // when
            League found = leagueRepository.findById(league.getId()).orElseThrow();

            // then
            assertThat(found.getLifecycle()).isEqualTo(LeagueLifecycle.PREPARING);
            assertThat(found.getGenerationJobId()).isEqualTo(league.getGenerationJobId());
            assertThat(found.getInviteCode()).isEqualTo(inviteCode);
            assertThat(found.isOfficial()).isFalse();
            assertThat(found.getFolderId()).isNull();
            assertThat(found.getJoinMode()).isEqualTo(LeagueJoinMode.CODE);
        }

        @Test
        void 바로_시작_여부가_보존되고_예약_시작은_false_다() {
            // given — V26 start_now
            League startNow = League.createByMember(UUID.randomUUID().toString(), "바로 리그", UUID.randomUUID().toString(),
                    LeagueJoinMode.PUBLIC, null, true, null, NOW.plusSeconds(7_200), UUID.randomUUID().toString(), NOW);
            League scheduled = memberLeague(UUID.randomUUID().toString(), LeagueJoinMode.PUBLIC, null);
            leagueRepository.save(startNow);
            leagueRepository.save(scheduled);
            em.flush();
            em.clear();

            // when
            League foundStartNow = leagueRepository.findById(startNow.getId()).orElseThrow();
            League foundScheduled = leagueRepository.findById(scheduled.getId()).orElseThrow();

            // then
            assertThat(foundStartNow.isStartNow()).isTrue();
            assertThat(foundStartNow.statusAt(NOW)).isEqualTo(LeagueStatus.PREPARING);
            assertThat(foundStartNow.confirmedStartsAt()).isNull();
            assertThat(foundScheduled.isStartNow()).isFalse();
        }

        @Test
        void 잡_id_와_초대_코드로_찾는다() {
            // given
            String inviteCode = code();
            League league = memberLeague(UUID.randomUUID().toString(), LeagueJoinMode.CODE, inviteCode);
            leagueRepository.save(league);
            em.flush();
            em.clear();

            // when & then
            assertThat(leagueRepository.findByGenerationJobId(league.getGenerationJobId())).map(League::getId)
                    .contains(league.getId());
            assertThat(leagueRepository.findByInviteCode(inviteCode)).map(League::getId).contains(league.getId());
            assertThat(leagueRepository.existsByInviteCode(inviteCode)).isTrue();
            assertThat(leagueRepository.existsByInviteCode("ZZZZZZ".equals(inviteCode) ? "YYYYYY" : "ZZZZZZ")).isFalse();
        }

        @Test
        void 초대_코드는_전역_유일하다() {
            // given
            String inviteCode = code();
            leagueRepository.save(memberLeague(UUID.randomUUID().toString(), LeagueJoinMode.CODE, inviteCode));
            em.flush();

            // when & then
            assertThatThrownBy(() -> {
                leagueRepository.save(memberLeague(UUID.randomUUID().toString(), LeagueJoinMode.CODE, inviteCode));
                em.flush();
            }).isInstanceOf(ConstraintViolationException.class).hasMessageContaining("uk_league_invite_code");
        }

        @Test
        void 동시_개설_후보는_내가_연_취소_아닌_종료_전_사용자_리그다() {
            // given
            String creator = UUID.randomUUID().toString();
            League open = memberLeague(creator, LeagueJoinMode.PUBLIC, null);
            League canceled = memberLeague(creator, LeagueJoinMode.PUBLIC, null);
            canceled.failPreparation();
            League others = memberLeague(UUID.randomUUID().toString(), LeagueJoinMode.PUBLIC, null);
            leagueRepository.save(open);
            leagueRepository.save(canceled);
            leagueRepository.save(others);
            em.flush();
            em.clear();

            // when
            List<String> found = leagueRepository.findOpenByCreator(creator, NOW).stream().map(League::getId).toList();

            // then
            assertThat(found).containsExactly(open.getId());
        }

        @Test
        void 목록_후보에서_취소된_리그는_빠진다() {
            // given
            League canceled = memberLeague(UUID.randomUUID().toString(), LeagueJoinMode.PUBLIC, null);
            canceled.failPreparation();
            leagueRepository.save(canceled);
            em.flush();
            em.clear();

            // when & then
            assertThat(leagueRepository.findListable(NOW)).extracting(League::getId).doesNotContain(canceled.getId());
        }
    }

    @Nested
    class 가져가기_기록 {
        @Test
        void 없으면_넣고_있으면_새_폴더로_바꾼다() {
            // given
            String leagueId = UUID.randomUUID().toString();
            importRepository.upsert(leagueId, "m1", "folder-a", NOW);
            em.flush();

            // when
            importRepository.upsert(leagueId, "m1", "folder-b", NOW.plusSeconds(1));
            em.flush();

            // then
            assertThat(importRepository.findFolderId(leagueId, "m1")).contains("folder-b");
            assertThat(importRepository.findFolderId(leagueId, "m2")).isEmpty();
        }
    }

    private League leagueBetween(LocalDate startDate, LocalDate endDate) {
        return League.reconstitute(UUID.randomUUID().toString(), "리그 " + startDate, "folder-1", "admin-1",
                LeagueJoinMode.PUBLIC, League.startOf(startDate), League.endOf(endDate), NOW);
    }

    @Nested
    class 리그 {
        @Test
        void 저장한_리그를_id로_읽고_상태_기간이_보존된다() {
            // given
            League league = leagueBetween(LocalDate.of(2026, 10, 25), LocalDate.of(2026, 10, 27));
            leagueRepository.save(league);
            em.flush();
            em.clear();

            // when
            League found = leagueRepository.findById(league.getId()).orElseThrow();

            // then
            assertThat(found.getTitle()).isEqualTo(league.getTitle());
            assertThat(found.getFolderId()).isEqualTo("folder-1");
            assertThat(found.getCreatorMemberId()).isEqualTo("admin-1");
            assertThat(found.getJoinMode()).isEqualTo(LeagueJoinMode.PUBLIC);
            assertThat(found.getStartsAt()).isEqualTo(league.getStartsAt());
            assertThat(found.getEndsAt()).isEqualTo(league.getEndsAt());
            assertThat(found.statusAt(NOW)).isEqualTo(LeagueStatus.UPCOMING);
        }

        @Test
        void 목록_후보는_기준_시각_뒤에_끝나는_리그를_시작_오름차순으로() {
            // given — ended(10-19~20) · running(10-22~24) · upcoming(10-30~31)
            League ended = leagueBetween(LocalDate.of(2026, 10, 19), LocalDate.of(2026, 10, 20));
            League running = leagueBetween(LocalDate.of(2026, 10, 22), LocalDate.of(2026, 10, 24));
            League upcoming = leagueBetween(LocalDate.of(2026, 10, 30), LocalDate.of(2026, 10, 31));
            leagueRepository.save(upcoming);
            leagueRepository.save(ended);
            leagueRepository.save(running);
            em.flush();
            em.clear();

            // when — DB 는 API 통합 테스트가 커밋한 리그와 공유되므로 이 테스트의 id 로만 거른다
            Set<String> mine = Set.of(ended.getId(), running.getId(), upcoming.getId());
            List<String> notEnded = leagueRepository.findListable(NOW).stream().map(League::getId).filter(mine::contains).toList();
            List<String> all = leagueRepository.findAllOrderByCreatedAtDesc().stream().map(League::getId).toList();

            // then
            assertThat(notEnded).containsExactly(running.getId(), upcoming.getId());
            assertThat(all).contains(ended.getId(), running.getId(), upcoming.getId());
        }
    }

    @Nested
    class 참가자 {
        @Test
        void 참가자_저장_조회_수_닉네임_존재() {
            // given
            League league = leagueBetween(LocalDate.of(2026, 10, 25), LocalDate.of(2026, 10, 27));
            leagueRepository.save(league);
            participantRepository.save(LeagueParticipant.join(league.getId(), "m1", "하나", NOW));
            participantRepository.save(LeagueParticipant.join(league.getId(), "m2", "둘", NOW.plusSeconds(1)));
            em.flush();
            em.clear();

            // when & then
            LeagueParticipant m1 = participantRepository.find(league.getId(), "m1").orElseThrow();
            assertThat(m1.getNickname()).isEqualTo("하나");
            assertThat(m1.getJoinedAt()).isEqualTo(NOW);
            assertThat(participantRepository.find(league.getId(), "ghost")).isEmpty();
            assertThat(participantRepository.findAll(league.getId())).hasSize(2);
            assertThat(participantRepository.count(league.getId())).isEqualTo(2);
            assertThat(participantRepository.existsByNickname(league.getId(), "하나")).isTrue();
            assertThat(participantRepository.existsByNickname(league.getId(), "셋")).isFalse();
        }

        @Test
        void 같은_리그_같은_닉네임은_유니크_키가_거부한다() {
            // given
            League league = leagueBetween(LocalDate.of(2026, 10, 25), LocalDate.of(2026, 10, 27));
            leagueRepository.save(league);
            participantRepository.save(LeagueParticipant.join(league.getId(), "m1", "같은이름", NOW));
            em.flush();

            // when & then
            assertThatThrownBy(() -> {
                participantRepository.save(LeagueParticipant.join(league.getId(), "m2", "같은이름", NOW));
                em.flush();
            }).isInstanceOf(ConstraintViolationException.class)
                    .hasMessageContaining("uk_league_participant_nickname");
        }

        @Test
        void 리그_삭제는_참가자와_풀이_기록도_지운다() {
            // given
            League league = leagueBetween(LocalDate.of(2026, 10, 25), LocalDate.of(2026, 10, 27));
            League other = leagueBetween(LocalDate.of(2026, 10, 25), LocalDate.of(2026, 10, 27));
            leagueRepository.save(league);
            leagueRepository.save(other);
            participantRepository.save(LeagueParticipant.join(league.getId(), "m1", "하나", NOW));
            participantRepository.save(LeagueParticipant.join(other.getId(), "m1", "하나", NOW));
            attemptRepository.insert(LeagueAttempt.record(league.getId(), "m1", "quiz-1", "a", true, 1_000L, NOW));
            attemptRepository.insert(LeagueAttempt.record(other.getId(), "m1", "quiz-1", "a", true, 1_000L, NOW));
            em.flush();
            em.clear();

            // when
            leagueRepository.delete(league.getId());
            em.flush();
            em.clear();

            // then
            assertThat(leagueRepository.findById(league.getId())).isEmpty();
            assertThat(participantRepository.findAll(league.getId())).isEmpty();
            assertThat(attemptRepository.findAttemptedQuizIds(league.getId(), "m1")).isEmpty();
            assertThat(participantRepository.findAll(other.getId())).hasSize(1);
            assertThat(attemptRepository.findAttemptedQuizIds(other.getId(), "m1")).containsExactly("quiz-1");
        }
    }
}
