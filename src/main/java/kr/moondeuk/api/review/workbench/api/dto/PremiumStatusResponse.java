package kr.moondeuk.api.review.workbench.api.dto;

import java.time.Instant;

// 현재 회원의 프리미엄 상태 — 구독 행이 없으면 expiresAt/store 는 null
public record PremiumStatusResponse(boolean premium, Instant expiresAt, String store) {
}
