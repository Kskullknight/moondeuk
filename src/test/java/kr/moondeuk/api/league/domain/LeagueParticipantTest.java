package kr.moondeuk.api.league.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import kr.moondeuk.api.league.exception.LeagueInvalidNicknameException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

// 참가자(스펙 D7): 리그용 닉네임 1~30자(trim 후). 회원 모델은 건드리지 않는다.
class LeagueParticipantTest {

    static final Instant NOW = Instant.parse("2026-10-20T03:00:00Z");

    @Nested
    class 닉네임 {
        @Test
        void 닉네임은_trim_후_저장() {
            // when
            LeagueParticipant p = LeagueParticipant.join("league-1", "member-1", "  문득이  ", NOW);

            // then
            assertThat(p.getNickname()).isEqualTo("문득이");
            assertThat(p.getLeagueId()).isEqualTo("league-1");
            assertThat(p.getMemberId()).isEqualTo("member-1");
            assertThat(p.getJoinedAt()).isEqualTo(NOW);
        }

        @Test
        void 빈_닉네임과_31자는_예외() {
            // when & then
            assertThatThrownBy(() -> LeagueParticipant.join("league-1", "member-1", "   ", NOW))
                    .isInstanceOf(LeagueInvalidNicknameException.class);
            assertThatThrownBy(() -> LeagueParticipant.join("league-1", "member-1", null, NOW))
                    .isInstanceOf(LeagueInvalidNicknameException.class);
            assertThatThrownBy(() -> LeagueParticipant.join("league-1", "member-1", "가".repeat(31), NOW))
                    .isInstanceOf(LeagueInvalidNicknameException.class);
        }

        @Test
        void 삼십자는_허용() {
            // when
            LeagueParticipant p = LeagueParticipant.join("league-1", "member-1", "가".repeat(30), NOW);

            // then
            assertThat(p.getNickname()).hasSize(30);
        }
    }
}
