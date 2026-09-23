package kr.moondeuk.api.credit.application;

import kr.moondeuk.api.credit.domain.CreditGrantDetail;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.credit.domain.repository.CreditGrantDetailRepository;
import kr.moondeuk.api.credit.domain.repository.CreditTransactionRepository;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AdminCreditService {

    private final CreditService creditService;
    private final CreditTransactionRepository transactionRepository;
    private final CreditGrantDetailRepository detailRepository;
    private final CreditProperties creditProperties;
    private final MemberRepository memberRepository;

    // 관리자 증정 — 기존 grant(멱등) + 사이드 테이블 detail을 한 트랜잭션으로 쓴다.
    // 같은 refId 재요청은 grant가 false를 돌려주므로 detail 중복 삽입도 일어나지 않는다.
    @Transactional
    public GrantResult grant(AdminGrantCommand cmd) {
        int max = creditProperties.adminGrantMax();
        if (cmd.amount() <= 0 || cmd.amount() > max) {
            throw new InvalidAdminGrantException(
                    "증정 크레딧은 1 이상 " + max + " 이하여야 합니다: " + cmd.amount());
        }

        if (memberRepository.findById(cmd.memberId()).isEmpty()) {
            throw new MemberNotFoundException(cmd.memberId());
        }

        boolean granted = creditService.grant(
                cmd.memberId(), CreditTransactionType.ADMIN_GRANT, cmd.refId(), cmd.amount());

        if (granted) {
            Long txId = transactionRepository
                    .findByTypeAndRefId(CreditTransactionType.ADMIN_GRANT, cmd.refId())
                    .orElseThrow(() -> new IllegalStateException(
                            "적립 직후 ADMIN_GRANT 행을 찾을 수 없습니다: " + cmd.refId()))
                    .getId();
            detailRepository.save(CreditGrantDetail.of(
                    txId, cmd.reasonCode(), cmd.memo(), cmd.grantedBy(), cmd.displayMessage()));
        }

        return new GrantResult(granted, creditService.balances(cmd.memberId()).purchased());
    }

    // 정정 — 잘못 준 증정을 음수 ADMIN_GRANT로 되돌린다(원장 수정/삭제 금지). CORRECTION detail 기록.
    // CONTRACT: refId는 원본 증정의 refId와 다른 새 UUID이어야 한다. CreditService.revoke 가 (type, refId)를
    // 멱등 키로 쓰므로, 역분개 행 조회 시 findByTypeAndRefId(ADMIN_GRANT, refId) 가 이 회수 행을 가리킨다.
    @Transactional
    public GrantResult reverse(String memberId, int amount, String refId, String memo, String grantedBy) {
        if (amount <= 0) {
            throw new InvalidAdminGrantException("회수 크레딧은 1 이상이어야 합니다: " + amount);
        }
        if (memberRepository.findById(memberId).isEmpty()) {
            throw new MemberNotFoundException(memberId);
        }

        boolean reversed = creditService.revoke(
                memberId, CreditTransactionType.ADMIN_GRANT, refId, amount);

        if (reversed) {
            Long txId = transactionRepository
                    .findByTypeAndRefId(CreditTransactionType.ADMIN_GRANT, refId)
                    .orElseThrow(() -> new IllegalStateException(
                            "회수 직후 ADMIN_GRANT 행을 찾을 수 없습니다: " + refId))
                    .getId();
            detailRepository.save(CreditGrantDetail.of(
                    txId, kr.moondeuk.api.credit.domain.ReasonCode.CORRECTION, memo, grantedBy, null));
        }

        return new GrantResult(reversed, creditService.balances(memberId).purchased());
    }
}
