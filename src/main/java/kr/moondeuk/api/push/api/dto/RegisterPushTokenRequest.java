package kr.moondeuk.api.push.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushTokenKind;

public record RegisterPushTokenRequest(
        @NotNull PushPlatform platform,
        @NotNull PushTokenKind kind,
        @NotBlank String token) {
}
