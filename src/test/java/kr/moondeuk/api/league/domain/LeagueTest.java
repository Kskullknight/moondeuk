package kr.moondeuk.api.league.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import kr.moondeuk.api.league.exception.LeagueAlreadyStartedException;
import kr.moondeuk.api.league.exception.LeagueInvalidPeriodException;
import kr.moondeuk.api.league.exception.LeagueInvalidTitleException;
import kr.moondeuk.api.league.exception.LeagueNotCreatorException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

// 리그 상태·기간 규칙(리그 v2). 시작일 00:00 KST 시작, 종료일 다음 날 00:00 KST 종료(배타). 하루 배정 없음 — 기간 내 전체 문제가 열린다.
class LeagueTest {

    // 2026-10-20 12:00 KST — 개설 시각(오늘 = 10-20)
    static final Instant NOW = Instant.parse("2026-10-20T03:00:00Z");
    static final LocalDate START = LocalDate.of(2026, 10, 23);
    static final LocalDate END = LocalDate.of(2026, 10, 25);

    private League league() {
        return League.create("가을 리그", "folder-1", "admin-1", START, END, NOW);
    }

    @Nested
    class 상태 {
        @Test
        void 시작일_00시_전은_UPCOMING_그_뒤는_RUNNING_종료일_다음날_00시부터_ENDED() {
            // given
            League league = league();

            // when & then — 10-23 00:00 KST = 10-22 15:00Z, 10-26 00:00 KST = 10-25 15:00Z
            assertThat(league.statusAt(Instant.parse("2026-10-22T14:59:59Z"))).isEqualTo(LeagueStatus.UPCOMING);
            assertThat(league.statusAt(Instant.parse("2026-10-22T15:00:00Z"))).isEqualTo(LeagueStatus.RUNNING);
            assertThat(league.statusAt(Instant.parse("2026-10-25T14:59:59Z"))).isEqualTo(LeagueStatus.RUNNING);
            assertThat(league.statusAt(Instant.parse("2026-10-25T15:00:00Z"))).isEqualTo(LeagueStatus.ENDED);
            assertThat(league.isRunningAt(Instant.parse("2026-10-24T00:00:00Z"))).isTrue();
        }
    }

    @Nested
    class 기간 {
        @Test
        void 시작_종료_경계는_KST_자정이다() {
            // given
            League league = league();

            // when & then
            assertThat(league.getStartsAt()).isEqualTo(Instant.parse("2026-10-22T15:00:00Z"));
            assertThat(league.getEndsAt()).isEqualTo(Instant.parse("2026-10-25T15:00:00Z"));
            assertThat(League.startOf(START)).isEqualTo(league.getStartsAt());
            assertThat(League.endOf(END)).isEqualTo(league.getEndsAt());
        }

        @Test
        void 생성_값이_보존되고_참가_방식은_PUBLIC이다() {
            // given & when
            League league = league();

            // then
            assertThat(league.getId()).isNotBlank();
            assertThat(league.getTitle()).isEqualTo("가을 리그");
            assertThat(league.getFolderId()).isEqualTo("folder-1");
            assertThat(league.getCreatorMemberId()).isEqualTo("admin-1");
            assertThat(league.getJoinMode()).isEqualTo(LeagueJoinMode.PUBLIC);
            assertThat(league.getCreatedAt()).isEqualTo(NOW);
        }

        @Test
        void 폴더_최소_문항_수는_10이다() {
            // when & then
            assertThat(League.MIN_QUIZ_COUNT).isEqualTo(10);
        }
    }

    @Nested
    class 검증 {
        @Test
        void 종료일이_시작일보다_빠르면_예외() {
            // when & then
            assertThatThrownBy(() -> League.create("리그", "folder-1", "admin-1", START, START.minusDays(1), NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
        }

        @Test
        void 시작일이_오늘보다_과거면_예외() {
            // given — 오늘은 10-20
            LocalDate yesterday = LocalDate.of(2026, 10, 19);

            // when & then
            assertThatThrownBy(() -> League.create("리그", "folder-1", "admin-1", yesterday, END, NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
        }

        @Test
        void 시작일이_오늘이면_예외_내일부터_허용() {
            // given — 오늘 00:00 은 이미 지나 개설 즉시 RUNNING 이 되어 아무도 참가·삭제할 수 없는 빈 리그가 남는다 → 내일부터만
            LocalDate today = LocalDate.of(2026, 10, 20);
            LocalDate tomorrow = today.plusDays(1);

            // when & then
            assertThatThrownBy(() -> League.create("리그", "folder-1", "admin-1", today, today, NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
            assertThat(League.create("리그", "folder-1", "admin-1", tomorrow, tomorrow, NOW).statusAt(NOW))
                    .isEqualTo(LeagueStatus.UPCOMING);
        }

        @Test
        void title_공백이면_예외() {
            // when & then
            assertThatThrownBy(() -> League.create("  ", "folder-1", "admin-1", START, END, NOW))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    // --- 리그 v3: 사용자 리그 ---

    static final Instant STARTS_AT = Instant.parse("2026-10-22T15:00:00Z"); // 10-23 00:00 KST
    static final Instant ENDS_AT = Instant.parse("2026-10-25T15:00:00Z");   // 10-26 00:00 KST

    private League memberLeague(LeagueJoinMode joinMode) {
        return League.createByMember("league-1", "  모두의 리그  ", "creator-1", joinMode, "ABC234", false, STARTS_AT,
                ENDS_AT, "job-1", NOW);
    }

    // 바로 시작(v3.1): 시작 시각 없이 종료만 — 생성 성공 순간 시작한다.
    private League startNowLeague() {
        return League.createByMember("league-2", "바로 리그", "creator-1", LeagueJoinMode.PUBLIC, null, true, null,
                ENDS_AT, "job-2", NOW);
    }

    @Nested
    class 운영_리그 {
        @Test
        void 관리자_개설은_official_이고_처음부터_READY_다() {
            // given & when
            League league = league();

            // then
            assertThat(league.isOfficial()).isTrue();
            assertThat(league.getLifecycle()).isEqualTo(LeagueLifecycle.READY);
            assertThat(league.getInviteCode()).isNull();
            assertThat(league.isCreatedBy("admin-1")).isFalse(); // 운영 리그는 개설자 권한이 없다
        }
    }

    @Nested
    class 사용자_리그_개설 {
        @Test
        void PREPARING_으로_폴더_없이_생기고_잡_id_와_제목을_보존한다() {
            // given & when
            League league = memberLeague(LeagueJoinMode.PUBLIC);

            // then
            assertThat(league.getId()).isEqualTo("league-1");
            assertThat(league.getTitle()).isEqualTo("모두의 리그");
            assertThat(league.getFolderId()).isNull();
            assertThat(league.getGenerationJobId()).isEqualTo("job-1");
            assertThat(league.isOfficial()).isFalse();
            assertThat(league.isCreatedBy("creator-1")).isTrue();
            assertThat(league.statusAt(NOW)).isEqualTo(LeagueStatus.PREPARING);
        }

        @Test
        void 사용자_리그는_공개든_코드든_초대_코드가_남는다() {
            // when & then
            assertThat(memberLeague(LeagueJoinMode.CODE).getInviteCode()).isEqualTo("ABC234");
            assertThat(memberLeague(LeagueJoinMode.PUBLIC).getInviteCode()).isEqualTo("ABC234");
        }

        @Test
        void 제목이_공백이거나_200자를_넘으면_LeagueInvalidTitleException() {
            // when & then
            assertThatThrownBy(() -> League.createByMember("l", " ", "c", LeagueJoinMode.PUBLIC, null, false, STARTS_AT, ENDS_AT, "j", NOW))
                    .isInstanceOf(LeagueInvalidTitleException.class);
            assertThatThrownBy(() -> League.validTitle("가".repeat(201))).isInstanceOf(LeagueInvalidTitleException.class);
            assertThat(League.validTitle("가".repeat(200))).hasSize(200);
        }
    }

    @Nested
    class 상태_파생 {
        @Test
        void PREPARING_인_채로_시작_시각이_지나면_CANCELED_로_본다() {
            // given
            League league = memberLeague(LeagueJoinMode.PUBLIC);

            // when & then — 저장값은 PREPARING 그대로(지연 판정)
            assertThat(league.statusAt(STARTS_AT.minusSeconds(1))).isEqualTo(LeagueStatus.PREPARING);
            assertThat(league.statusAt(STARTS_AT)).isEqualTo(LeagueStatus.CANCELED);
            assertThat(league.getLifecycle()).isEqualTo(LeagueLifecycle.PREPARING);
        }

        @Test
        void 생성_성공이_시작_전이면_READY_가_되고_날짜로_파생한다() {
            // given
            League league = memberLeague(LeagueJoinMode.PUBLIC);

            // when
            boolean ready = league.completePreparation("folder-9", STARTS_AT.minusSeconds(1));

            // then
            assertThat(ready).isTrue();
            assertThat(league.getFolderId()).isEqualTo("folder-9");
            assertThat(league.getLifecycle()).isEqualTo(LeagueLifecycle.READY);
            assertThat(league.statusAt(STARTS_AT.minusSeconds(1))).isEqualTo(LeagueStatus.UPCOMING);
            assertThat(league.statusAt(STARTS_AT)).isEqualTo(LeagueStatus.RUNNING);
        }

        @Test
        void 생성_성공이_시작_시각_이후면_CANCELED_로_확정하고_폴더는_기록한다() {
            // given
            League league = memberLeague(LeagueJoinMode.PUBLIC);

            // when
            boolean ready = league.completePreparation("folder-9", STARTS_AT);

            // then
            assertThat(ready).isFalse();
            assertThat(league.getFolderId()).isEqualTo("folder-9");
            assertThat(league.getLifecycle()).isEqualTo(LeagueLifecycle.CANCELED);
            assertThat(league.statusAt(NOW)).isEqualTo(LeagueStatus.CANCELED);
        }

        @Test
        void 이미_취소된_리그에_생성_성공이_와도_CANCELED_그대로다() {
            // given
            League league = memberLeague(LeagueJoinMode.PUBLIC);
            league.cancelBy("creator-1", NOW);

            // when
            boolean ready = league.completePreparation("folder-9", NOW);

            // then
            assertThat(ready).isFalse();
            assertThat(league.statusAt(NOW)).isEqualTo(LeagueStatus.CANCELED);
        }

        @Test
        void 생성_실패는_CANCELED() {
            // given
            League league = memberLeague(LeagueJoinMode.PUBLIC);

            // when
            league.failPreparation();

            // then
            assertThat(league.statusAt(NOW)).isEqualTo(LeagueStatus.CANCELED);
        }

        @Test
        void 동시_개설에_세는_상태는_PREPARING_UPCOMING_RUNNING() {
            // given
            League preparing = memberLeague(LeagueJoinMode.PUBLIC);
            League ready = memberLeague(LeagueJoinMode.PUBLIC);
            ready.completePreparation("f", NOW);
            League canceled = memberLeague(LeagueJoinMode.PUBLIC);
            canceled.failPreparation();

            // when & then
            assertThat(preparing.isActiveAt(NOW)).isTrue();
            assertThat(ready.isActiveAt(NOW)).isTrue();                                  // UPCOMING
            assertThat(ready.isActiveAt(STARTS_AT)).isTrue();                            // RUNNING
            assertThat(ready.isActiveAt(Instant.parse("2026-10-25T15:00:00Z"))).isFalse(); // ENDED
            assertThat(canceled.isActiveAt(NOW)).isFalse();
            assertThat(preparing.isActiveAt(STARTS_AT)).isFalse();                       // 지연 CANCELED
        }
    }

    @Nested
    class 취소 {
        @Test
        void 개설자는_시작_전_PREPARING_과_UPCOMING_을_취소할_수_있다() {
            // given
            League preparing = memberLeague(LeagueJoinMode.PUBLIC);
            League upcoming = memberLeague(LeagueJoinMode.PUBLIC);
            upcoming.completePreparation("f", NOW);

            // when
            preparing.cancelBy("creator-1", NOW);
            upcoming.cancelBy("creator-1", NOW);

            // then
            assertThat(preparing.statusAt(NOW)).isEqualTo(LeagueStatus.CANCELED);
            assertThat(upcoming.statusAt(NOW)).isEqualTo(LeagueStatus.CANCELED);
        }

        @Test
        void 개설자가_아니면_LeagueNotCreatorException_운영_리그도_마찬가지() {
            // given
            League league = memberLeague(LeagueJoinMode.PUBLIC);

            // when & then
            assertThatThrownBy(() -> league.cancelBy("someone", NOW)).isInstanceOf(LeagueNotCreatorException.class);
            assertThatThrownBy(() -> league().cancelBy("admin-1", NOW)).isInstanceOf(LeagueNotCreatorException.class);
        }

        @Test
        void 시작한_리그는_LeagueAlreadyStartedException() {
            // given
            League league = memberLeague(LeagueJoinMode.PUBLIC);
            league.completePreparation("f", NOW);

            // when & then
            assertThatThrownBy(() -> league.cancelBy("creator-1", STARTS_AT))
                    .isInstanceOf(LeagueAlreadyStartedException.class);
        }

        @Test
        void 이미_취소된_리그를_다시_취소해도_그대로다() {
            // given
            League league = memberLeague(LeagueJoinMode.PUBLIC);
            league.failPreparation();

            // when
            league.cancelBy("creator-1", NOW);

            // then
            assertThat(league.statusAt(NOW)).isEqualTo(LeagueStatus.CANCELED);
        }
    }

    @Nested
    class 목록_노출 {
        static final Instant RUNNING_AT = STARTS_AT.plusSeconds(60);
        static final Instant ENDED_AT = Instant.parse("2026-10-26T00:00:00Z");

        League ready(LeagueJoinMode mode) {
            League league = memberLeague(mode);
            league.completePreparation("f", NOW);
            return league;
        }

        @Test
        void 운영_리그는_시작_전과_진행_중은_모두에게_종료는_참가자에게만() {
            // given
            League league = league();

            // when & then
            assertThat(league.isListedFor("anyone", false, NOW)).isTrue();
            assertThat(league.isListedFor("anyone", false, RUNNING_AT)).isTrue();
            assertThat(league.isListedFor("anyone", false, ENDED_AT)).isFalse();
            assertThat(league.isListedFor("anyone", true, ENDED_AT)).isTrue();
        }

        @Test
        void PUBLIC_사용자_리그는_PREPARING_을_개설자에게만_보인다() {
            // given
            League preparing = memberLeague(LeagueJoinMode.PUBLIC);
            League ready = ready(LeagueJoinMode.PUBLIC);

            // when & then
            assertThat(preparing.isListedFor("creator-1", true, NOW)).isTrue();
            assertThat(preparing.isListedFor("other", false, NOW)).isFalse();
            assertThat(ready.isListedFor("other", false, NOW)).isTrue();
            assertThat(ready.isListedFor("other", false, RUNNING_AT)).isTrue();
            assertThat(ready.isListedFor("other", false, ENDED_AT)).isFalse();
            assertThat(ready.isListedFor("other", true, ENDED_AT)).isTrue();
        }

        @Test
        void CODE_사용자_리그는_참가자와_개설자에게만_보인다() {
            // given
            League preparing = memberLeague(LeagueJoinMode.CODE);
            League ready = ready(LeagueJoinMode.CODE);

            // when & then
            assertThat(preparing.isListedFor("creator-1", true, NOW)).isTrue();
            assertThat(ready.isListedFor("other", false, NOW)).isFalse();
            assertThat(ready.isListedFor("other", false, RUNNING_AT)).isFalse();
            assertThat(ready.isListedFor("joiner", true, NOW)).isTrue();
            assertThat(ready.isListedFor("joiner", true, RUNNING_AT)).isTrue();
            assertThat(ready.isListedFor("joiner", true, ENDED_AT)).isTrue();
        }

        @Test
        void CANCELED_는_누구에게도_목록에_없다() {
            // given
            League league = ready(LeagueJoinMode.PUBLIC);
            league.cancelBy("creator-1", NOW);

            // when & then
            assertThat(league.isListedFor("creator-1", true, NOW)).isFalse();
            assertThat(league.isListedFor("other", false, NOW)).isFalse();
        }
    }

    @Nested
    class 가져가기_기간 {
        @Test
        void 마감은_종료_후_N일이고_참가자_ENDED_마감_전에만_가능하다() {
            // given — endsAt = 10-26 00:00 KST = 10-25T15:00Z
            League league = league();
            Instant deadline = Instant.parse("2026-11-24T15:00:00Z");

            // when & then
            assertThat(league.importDeadline(30)).isEqualTo(deadline);
            assertThat(league.isImportableBy("member-1", true, deadline.minusSeconds(1), 30)).isTrue();
            assertThat(league.isImportableBy("member-1", true, deadline, 30)).isFalse();
            assertThat(league.isImportableBy("member-1", false, deadline.minusSeconds(1), 30)).isFalse();
            assertThat(league.isImportableBy("member-1", true, STARTS_AT, 30)).isFalse(); // 진행 중
        }

        @Test
        void 기존_문제집으로_연_리그의_개설자는_원본이_있어_가져갈_수_없고_참가자는_가져간다() {
            // given — 종료된 폴더 리그(개설자 creator-1)
            Instant now = ENDS_AT.plusSeconds(1);
            League fromFolder = League.createFromFolder("league-3", "리그", "creator-1", LeagueJoinMode.PUBLIC, "ABC234",
                    false, STARTS_AT, ENDS_AT, "folder-copy", NOW);
            League generated = memberLeague(LeagueJoinMode.PUBLIC);
            generated.completePreparation("folder-gen", NOW);

            // when & then
            assertThat(fromFolder.ownsOriginalFolder("creator-1")).isTrue();
            assertThat(fromFolder.ownsOriginalFolder("member-1")).isFalse();
            assertThat(fromFolder.isImportableBy("creator-1", true, now, 30)).isFalse();
            assertThat(fromFolder.isImportableBy("member-1", true, now, 30)).isTrue();
            // 생성 잡으로 연 리그의 개설자는 원본이 없으니 가져간다
            assertThat(generated.ownsOriginalFolder("creator-1")).isFalse();
            assertThat(generated.isImportableBy("creator-1", true, now, 30)).isTrue();
        }
    }

    @Nested
    class 바로_시작 {
        static final Instant CUTOFF = ENDS_AT.minus(Duration.ofHours(1)); // 종료 1시간 전

        @Test
        void startNow_로_PREPARING_에_생기고_확정_시작_시각은_없다() {
            // given & when
            League league = startNowLeague();

            // then
            assertThat(league.isStartNow()).isTrue();
            assertThat(league.statusAt(NOW)).isEqualTo(LeagueStatus.PREPARING);
            assertThat(league.confirmedStartsAt()).isNull();
            assertThat(memberLeague(LeagueJoinMode.PUBLIC).isStartNow()).isFalse();
            assertThat(memberLeague(LeagueJoinMode.PUBLIC).confirmedStartsAt()).isEqualTo(STARTS_AT);
        }

        @Test
        void PREPARING_인_채로_종료_1시간_전이_되면_CANCELED_로_본다() {
            // given
            League league = startNowLeague();

            // when & then — 예약 시작과 달리 시작 시각이 아니라 종료 1시간 전이 기준
            assertThat(league.statusAt(CUTOFF.minusSeconds(1))).isEqualTo(LeagueStatus.PREPARING);
            assertThat(league.statusAt(CUTOFF)).isEqualTo(LeagueStatus.CANCELED);
            assertThat(league.getLifecycle()).isEqualTo(LeagueLifecycle.PREPARING);
        }

        @Test
        void 생성_성공_시각이_시작_시각이_되고_곧바로_RUNNING() {
            // given
            League league = startNowLeague();
            Instant succeededAt = NOW.plus(Duration.ofMinutes(3)).plusMillis(700);

            // when
            boolean ready = league.completePreparation("folder-9", succeededAt);

            // then
            assertThat(ready).isTrue();
            assertThat(league.getLifecycle()).isEqualTo(LeagueLifecycle.READY);
            assertThat(league.getStartsAt()).isEqualTo(NOW.plus(Duration.ofMinutes(3))); // 초 단위로 버림
            assertThat(league.confirmedStartsAt()).isEqualTo(league.getStartsAt());
            assertThat(league.statusAt(succeededAt)).isEqualTo(LeagueStatus.RUNNING);
            assertThat(league.statusAt(ENDS_AT)).isEqualTo(LeagueStatus.ENDED);
        }

        @Test
        void 생성_성공이_종료_1시간_전_이후면_CANCELED_이고_시작_시각은_확정하지_않는다() {
            // given
            League league = startNowLeague();

            // when
            boolean ready = league.completePreparation("folder-9", CUTOFF);

            // then
            assertThat(ready).isFalse();
            assertThat(league.getFolderId()).isEqualTo("folder-9");
            assertThat(league.getLifecycle()).isEqualTo(LeagueLifecycle.CANCELED);
            assertThat(league.confirmedStartsAt()).isNull();
        }

        @Test
        void 준비_중엔_개설자가_취소할_수_있다() {
            // given
            League league = startNowLeague();

            // when
            league.cancelBy("creator-1", NOW);

            // then
            assertThat(league.statusAt(NOW)).isEqualTo(LeagueStatus.CANCELED);
        }

        @Test
        void 시작_시각_없이_만들면_예약_시작은_LeagueInvalidPeriodException() {
            // when & then
            assertThatThrownBy(() -> League.createByMember("l", "리그", "c", LeagueJoinMode.PUBLIC, null, false, null,
                    ENDS_AT, "j", NOW)).isInstanceOf(LeagueInvalidPeriodException.class);
            assertThatThrownBy(() -> League.createByMember("l", "리그", "c", LeagueJoinMode.PUBLIC, null, true, null,
                    null, "j", NOW)).isInstanceOf(LeagueInvalidPeriodException.class);
        }
    }

    @Nested
    class 참가_가능_상태 {
        static final Instant RUNNING_AT = STARTS_AT.plusSeconds(60);

        @Test
        void 사용자_리그는_PREPARING_UPCOMING_RUNNING_에_참가할_수_있다() {
            // given
            League preparing = memberLeague(LeagueJoinMode.PUBLIC);
            League ready = memberLeague(LeagueJoinMode.CODE);
            ready.completePreparation("f", NOW);

            // when & then
            assertThat(preparing.isJoinableStatusAt(NOW)).isTrue();
            assertThat(ready.isJoinableStatusAt(NOW)).isTrue();          // UPCOMING
            assertThat(ready.isJoinableStatusAt(RUNNING_AT)).isTrue();   // RUNNING(v3.1)
            assertThat(ready.isJoinableStatusAt(ENDS_AT)).isFalse();     // ENDED
            assertThat(preparing.isJoinableStatusAt(STARTS_AT)).isFalse(); // 지연 CANCELED
        }

        @Test
        void 운영_리그는_시작_전에만_참가할_수_있다() {
            // given
            League league = league();

            // when & then
            assertThat(league.isJoinableStatusAt(NOW)).isTrue();
            assertThat(league.isJoinableStatusAt(RUNNING_AT)).isFalse();
        }
    }

    // 기존 문제집(복사본)으로 여는 사용자 리그: 생성 잡 없이 폴더가 붙은 채 READY 로 생긴다.
    @Nested
    class 기존_문제집으로_개설 {
        private League fromFolder() {
            return League.createFromFolder("league-3", "  내 문제집 리그 ", "creator-1", LeagueJoinMode.CODE, "ABC234",
                    false, STARTS_AT, ENDS_AT, "folder-copy", NOW);
        }

        @Test
        void 폴더가_붙은_채_READY_로_생기고_생성_잡은_없다() {
            // given & when
            League league = fromFolder();

            // then
            assertThat(league.getLifecycle()).isEqualTo(LeagueLifecycle.READY);
            assertThat(league.getFolderId()).isEqualTo("folder-copy");
            assertThat(league.getGenerationJobId()).isNull();
            assertThat(league.getTitle()).isEqualTo("내 문제집 리그");
            assertThat(league.isOfficial()).isFalse();
            assertThat(league.isStartNow()).isFalse();
            assertThat(league.getInviteCode()).isEqualTo("ABC234");
            assertThat(league.isCreatedBy("creator-1")).isTrue();
            assertThat(league.statusAt(NOW)).isEqualTo(LeagueStatus.UPCOMING);
            assertThat(league.confirmedStartsAt()).isEqualTo(STARTS_AT);
        }

        @Test
        void 바로_시작이면_개설_시각이_초_단위로_시작_시각이_되어_곧바로_RUNNING_이다() {
            // given
            Instant now = Instant.parse("2026-10-20T03:00:00.750Z");

            // when — 시작 시각을 줘도 무시한다
            League league = League.createFromFolder("league-3", "리그", "creator-1", LeagueJoinMode.PUBLIC, "ABC234",
                    true, STARTS_AT, ENDS_AT, "folder-copy", now);

            // then
            assertThat(league.isStartNow()).isTrue();
            assertThat(league.getStartsAt()).isEqualTo(Instant.parse("2026-10-20T03:00:00Z"));
            assertThat(league.confirmedStartsAt()).isEqualTo(league.getStartsAt());
            assertThat(league.statusAt(now)).isEqualTo(LeagueStatus.RUNNING);
        }

        @Test
        void 폴더로_연_리그만_isOpenedFromFolder_다() {
            // when & then
            assertThat(fromFolder().isOpenedFromFolder()).isTrue();
            assertThat(memberLeague(LeagueJoinMode.PUBLIC).isOpenedFromFolder()).isFalse();
            assertThat(league().isOpenedFromFolder()).isFalse();
        }

        @Test
        void 제목_공백_종료_없음_예약인데_시작_없음은_예외() {
            // when & then
            assertThatThrownBy(() -> League.createFromFolder("l", " ", "c", LeagueJoinMode.PUBLIC, null, false,
                    STARTS_AT, ENDS_AT, "f", NOW)).isInstanceOf(LeagueInvalidTitleException.class);
            assertThatThrownBy(() -> League.createFromFolder("l", "리그", "c", LeagueJoinMode.PUBLIC, null, false,
                    STARTS_AT, null, "f", NOW)).isInstanceOf(LeagueInvalidPeriodException.class);
            assertThatThrownBy(() -> League.createFromFolder("l", "리그", "c", LeagueJoinMode.PUBLIC, null, false,
                    null, ENDS_AT, "f", NOW)).isInstanceOf(LeagueInvalidPeriodException.class);
        }
    }
}
