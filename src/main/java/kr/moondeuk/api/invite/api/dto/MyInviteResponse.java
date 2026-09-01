package kr.moondeuk.api.invite.api.dto;

public record MyInviteResponse(String code, String shareUrl, long invitedCount) {
}
