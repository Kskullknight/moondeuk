package kr.moondeuk.api.credit.api.dto;

import kr.moondeuk.api.credit.application.GrantResult;

public record AdminGrantResponse(boolean granted, int balanceAfter) {
    public static AdminGrantResponse from(GrantResult result) {
        return new AdminGrantResponse(result.granted(), result.balanceAfter());
    }
}
