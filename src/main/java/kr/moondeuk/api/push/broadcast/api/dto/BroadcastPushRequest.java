package kr.moondeuk.api.push.broadcast.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** kind 는 reminder_log PK(member_id, kind) 멱등 키 — varchar(20) 안쪽이어야 한다. */
public record BroadcastPushRequest(
        @NotBlank @Size(max = 20) String kind,
        @NotBlank String title,
        @NotBlank String body,
        @NotBlank String deeplinkType,
        boolean dryRun) {
}
