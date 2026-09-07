package kr.moondeuk.api.invite.api.dto;

import java.time.Instant;

public record MyInviteResponse(
        String code,
        String shareUrl,
        long invitedCount,
        Instant invitableUntil,
        boolean canInvite) {
}
