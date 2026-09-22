package kr.moondeuk.api.credit.domain;

import java.time.Instant;

// 미확인 고지 대상 증정 1건(원장 amount·시각 + detail 메타 조인 결과)
public record PendingAnnouncement(Long id, int amount, ReasonCode reasonCode,
                                  String displayMessage, Instant grantedAt) {
}
