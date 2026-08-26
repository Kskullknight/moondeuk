package kr.moondeuk.api.billing.api.dto;

import kr.moondeuk.api.billing.application.EntitlementService.Entitlement;

public record EntitlementResponse(String tier, Credit credit, MonthlyQuota monthlyQuota) {

    public record Credit(int balance) {
    }

    public record MonthlyQuota(int limit, int used, int remaining) {
    }

    public static EntitlementResponse from(Entitlement entitlement) {
        return new EntitlementResponse(
                entitlement.premium() ? "premium" : "free",
                new Credit(entitlement.creditBalance()),
                entitlement.monthlyQuota() == null ? null : new MonthlyQuota(
                        entitlement.monthlyQuota().limit(),
                        entitlement.monthlyQuota().used(),
                        entitlement.monthlyQuota().remaining()));
    }
}
