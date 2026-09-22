package kr.moondeuk.api.credit.application;

public record GrantResult(boolean granted, int balanceAfter) {
}
