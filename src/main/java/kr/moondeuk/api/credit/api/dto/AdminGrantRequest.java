package kr.moondeuk.api.credit.api.dto;

import kr.moondeuk.api.credit.domain.ReasonCode;

public record AdminGrantRequest(
        String memberId,
        int amount,
        ReasonCode reasonCode,
        String memo,
        String refId,
        String displayMessage
) {
}
