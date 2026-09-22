package kr.moondeuk.api.credit.application;

import kr.moondeuk.api.credit.domain.ReasonCode;

public record AdminGrantCommand(
        String memberId,
        int amount,
        ReasonCode reasonCode,
        String memo,
        String refId,
        String displayMessage,
        String grantedBy
) {
}
