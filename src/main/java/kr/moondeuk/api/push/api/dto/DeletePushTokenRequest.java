package kr.moondeuk.api.push.api.dto;

import jakarta.validation.constraints.NotBlank;

public record DeletePushTokenRequest(@NotBlank String token) {
}
