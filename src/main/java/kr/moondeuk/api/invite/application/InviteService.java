package kr.moondeuk.api.invite.application;

import kr.moondeuk.api.invite.api.dto.MyInviteResponse;
import kr.moondeuk.api.invite.domain.InviteCode;
import kr.moondeuk.api.invite.domain.InviteCodeGenerator;
import kr.moondeuk.api.invite.domain.InviteRedemption;
import kr.moondeuk.api.invite.domain.repository.InviteCodeRepository;
import kr.moondeuk.api.invite.domain.repository.InviteRedemptionRepository;
import kr.moondeuk.api.invite.exception.AlreadyRedeemedException;
import kr.moondeuk.api.invite.exception.InviteCodeNotFoundException;
import kr.moondeuk.api.invite.exception.MutualInviteException;
import kr.moondeuk.api.invite.exception.RedeemWindowExpiredException;
import kr.moondeuk.api.invite.exception.SelfInviteException;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.member.exception.MemberNotFoundException;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;

@Service
@RequiredArgsConstructor
public class InviteService {

    private static final int MAX_CODE_GENERATION_ATTEMPTS = 5;
    // 가입 후 초대 참여(코드 등록·진입점 노출) 공통 윈도 — 클라 노출 기준과 서버 판정이 같아야 한다 (DEV-480·499)
    private static final Duration INVITE_WINDOW = Duration.ofDays(7);

    private final InviteCodeRepository inviteCodeRepository;
    private final InviteRedemptionRepository inviteRedemptionRepository;
    private final InviteCodeGenerator inviteCodeGenerator;
    private final InviteProperties inviteProperties;
    private final MemberRepository memberRepository;
    private final PostHogAnalytics postHogAnalytics;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional
    public MyInviteResponse getMyInvite(String memberId) {
        InviteCode inviteCode = inviteCodeRepository.findByMemberId(memberId)
                .orElseGet(() -> issueCodeSafely(memberId));
        long invitedCount = inviteRedemptionRepository.countByInviterMemberId(memberId);
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new MemberNotFoundException(memberId));
        Instant invitableUntil = member.getCreatedAt().plus(INVITE_WINDOW);
        return new MyInviteResponse(
                inviteCode.getCode(),
                inviteProperties.shareUrl(),
                invitedCount,
                invitableUntil,
                !Instant.now().isAfter(invitableUntil));
    }

    private InviteCode issueCodeSafely(String memberId) {
        try {
            return inviteCodeRepository.save(InviteCode.issue(memberId, generateUniqueCode()));
        } catch (DataIntegrityViolationException e) {
            // 동시 최초 조회 race — 먼저 발급된 코드를 재조회
            return inviteCodeRepository.findByMemberId(memberId)
                    .orElseThrow(() -> e);
        }
    }

    @Transactional
    public void redeem(String memberId, String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("초대 코드가 비어 있습니다.");
        }
        InviteCode inviteCode = inviteCodeRepository.findByCode(code)
                .orElseThrow(() -> new InviteCodeNotFoundException(code));
        Member inviter = memberRepository.findById(inviteCode.getMemberId())
                .filter(member -> !member.isWithdrawn())
                .orElseThrow(() -> new InviteCodeNotFoundException(code));

        if (inviter.getMemberId().equals(memberId)) {
            throw new SelfInviteException();
        }

        Member invitee = memberRepository.findById(memberId)
                .orElseThrow(() -> new MemberNotFoundException(memberId));

        if (Instant.now().isAfter(invitee.getCreatedAt().plus(INVITE_WINDOW))) {
            throw new RedeemWindowExpiredException();
        }

        String subjectHash = InviteRedemption.subjectHashOf(invitee.getProvider(), invitee.getExternalSubject());
        if (inviteRedemptionRepository.existsByInviteeMemberId(memberId)
                || inviteRedemptionRepository.existsByInviteeSubjectHash(subjectHash)) {
            throw new AlreadyRedeemedException();
        }

        // 맞초대 차단(DEV-476) — 코드 주인이 이미 나에게 초대 귀속된 관계면 역방향 귀속(이중 보상)을 막는다
        if (inviteRedemptionRepository.existsByInviterMemberIdAndInviteeMemberId(memberId, inviter.getMemberId())) {
            throw new MutualInviteException();
        }

        try {
            InviteRedemption redemption = inviteRedemptionRepository.save(
                    InviteRedemption.record(inviter.getMemberId(), memberId, subjectHash, code));
            postHogAnalytics.inviteRedeemed(inviter.getMemberId(), memberId);
            eventPublisher.publishEvent(new InviteRedeemedEvent(
                    inviter.getMemberId(), memberId, redemption.getId()));
        } catch (DataIntegrityViolationException e) {
            // 동시 요청 race — UNIQUE 제약이 최종 방어선. pair_key 충돌이면 맞초대, 나머지는 중복 귀속
            if (isMutualPairViolation(e)) {
                throw new MutualInviteException();
            }
            throw new AlreadyRedeemedException();
        }
    }

    private static boolean isMutualPairViolation(DataIntegrityViolationException e) {
        String message = String.valueOf(e.getMostSpecificCause().getMessage());
        return message.toLowerCase().contains("uk_invite_redemption_pair");
    }

    private String generateUniqueCode() {
        for (int attempt = 0; attempt < MAX_CODE_GENERATION_ATTEMPTS; attempt++) {
            String code = inviteCodeGenerator.generate();
            if (!inviteCodeRepository.existsByCode(code)) {
                return code;
            }
        }
        throw new IllegalStateException("초대 코드 생성 충돌이 반복됩니다. 코드 길이 확장을 검토하세요.");
    }
}
