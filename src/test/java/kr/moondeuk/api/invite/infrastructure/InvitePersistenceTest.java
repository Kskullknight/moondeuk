package kr.moondeuk.api.invite.infrastructure;

import kr.moondeuk.api.invite.domain.InviteCode;
import kr.moondeuk.api.invite.domain.InviteRedemption;
import kr.moondeuk.api.invite.domain.repository.InviteCodeRepository;
import kr.moondeuk.api.invite.domain.repository.InviteRedemptionRepository;
import kr.moondeuk.api.invite.infrastructure.persistence.InviteCodeJpaRepository;
import kr.moondeuk.api.invite.infrastructure.persistence.InviteRedemptionJpaRepository;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InvitePersistenceTest extends AbstractPersistenceTest {

    @Autowired
    InviteCodeRepository inviteCodeRepository;

    @Autowired
    InviteRedemptionRepository inviteRedemptionRepository;

    @Autowired
    InviteCodeJpaRepository inviteCodeJpaRepository;

    @Autowired
    InviteRedemptionJpaRepository inviteRedemptionJpaRepository;

    @Test
    void 초대_코드를_저장하고_회원과_코드로_조회한다() {
        String memberId = UUID.randomUUID().toString();
        inviteCodeRepository.save(InviteCode.issue(memberId, "MDK3F7QA"));

        assertThat(inviteCodeRepository.findByMemberId(memberId)).isPresent();
        assertThat(inviteCodeRepository.findByCode("MDK3F7QA")).isPresent();
        assertThat(inviteCodeRepository.existsByCode("MDK3F7QA")).isTrue();
        assertThat(inviteCodeRepository.existsByCode("XXXXXXXX")).isFalse();
    }

    @Test
    void 같은_코드는_두_번_저장할_수_없다() {
        inviteCodeRepository.save(InviteCode.issue(UUID.randomUUID().toString(), "DUPCODE1"));

        assertThatThrownBy(() -> {
            inviteCodeRepository.save(InviteCode.issue(UUID.randomUUID().toString(), "DUPCODE1"));
            inviteCodeJpaRepository.flush();
        }).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 귀속_기록을_저장하고_존재_여부와_카운트를_조회한다() {
        String inviter = UUID.randomUUID().toString();
        String invitee = UUID.randomUUID().toString();
        String hash = InviteRedemption.subjectHashOf(LoginProvider.GOOGLE, "sub-1");

        inviteRedemptionRepository.save(InviteRedemption.record(inviter, invitee, hash, "MDK3F7QA"));

        assertThat(inviteRedemptionRepository.existsByInviteeMemberId(invitee)).isTrue();
        assertThat(inviteRedemptionRepository.existsByInviteeSubjectHash(hash)).isTrue();
        assertThat(inviteRedemptionRepository.countByInviterMemberId(inviter)).isEqualTo(1);
    }

    @Test
    void 같은_소셜_계정_해시는_두_번_귀속될_수_없다() {
        String hash = InviteRedemption.subjectHashOf(LoginProvider.GOOGLE, "sub-dup");
        inviteRedemptionRepository.save(InviteRedemption.record(
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), hash, "CODE0001"));

        assertThatThrownBy(() -> {
            inviteRedemptionRepository.save(InviteRedemption.record(
                    UUID.randomUUID().toString(), UUID.randomUUID().toString(), hash, "CODE0002"));
            inviteRedemptionJpaRepository.flush();
        }).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 역방향_쌍은_pair_key_UNIQUE로_저장할_수_없다() {
        String a = UUID.randomUUID().toString();
        String b = UUID.randomUUID().toString();
        inviteRedemptionRepository.save(InviteRedemption.record(
                a, b, InviteRedemption.subjectHashOf(LoginProvider.GOOGLE, "sub-pair-1"), "CODE0001"));

        assertThatThrownBy(() -> {
            inviteRedemptionRepository.save(InviteRedemption.record(
                    b, a, InviteRedemption.subjectHashOf(LoginProvider.GOOGLE, "sub-pair-2"), "CODE0002"));
            inviteRedemptionJpaRepository.flush();
        }).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 익명화되면_pair_key도_null이_되어_UNIQUE_충돌이_없다() {
        String a = UUID.randomUUID().toString();
        String b = UUID.randomUUID().toString();
        InviteRedemption redemption = InviteRedemption.record(
                a, b, InviteRedemption.subjectHashOf(LoginProvider.GOOGLE, "sub-pair-3"), "CODE0003");
        assertThat(redemption.getPairKey()).isNotNull();

        redemption.anonymizeMember(b);
        assertThat(redemption.getPairKey()).isNull();
    }

    @Test
    void subjectHashOf는_SHA256_hex_64자를_반환하고_같은_입력에_같은_값을_낸다() {
        String a = InviteRedemption.subjectHashOf(LoginProvider.GOOGLE, "sub-1");
        String b = InviteRedemption.subjectHashOf(LoginProvider.GOOGLE, "sub-1");
        String c = InviteRedemption.subjectHashOf(LoginProvider.APPLE, "sub-1");

        assertThat(a).hasSize(64).matches("[0-9a-f]+").isEqualTo(b).isNotEqualTo(c);
    }

    @Test
    void anonymizeMember는_이미_null인_필드를_포함한_경우에도_안전하게_동작한다() {
        String inviter = UUID.randomUUID().toString();
        String invitee = UUID.randomUUID().toString();
        String hash = InviteRedemption.subjectHashOf(LoginProvider.GOOGLE, "sub-2");

        // record 생성
        InviteRedemption redemption = InviteRedemption.record(inviter, invitee, hash, "MDK3F7QA");
        assertThat(redemption.getInviterMemberId()).isEqualTo(inviter);
        assertThat(redemption.getInviteeMemberId()).isEqualTo(invitee);

        // 첫 번째 익명화: inviter 삭제
        redemption.anonymizeMember(inviter);
        assertThat(redemption.getInviterMemberId()).isNull();
        assertThat(redemption.getInviteeMemberId()).isEqualTo(invitee);

        // 두 번째 익명화: 이미 null인 inviterMemberId를 대상으로 다시 호출해도 예외 없음
        redemption.anonymizeMember(inviter);
        assertThat(redemption.getInviterMemberId()).isNull();
        assertThat(redemption.getInviteeMemberId()).isEqualTo(invitee);

        // 세 번째 익명화: invitee 삭제
        redemption.anonymizeMember(invitee);
        assertThat(redemption.getInviterMemberId()).isNull();
        assertThat(redemption.getInviteeMemberId()).isNull();
    }
}
