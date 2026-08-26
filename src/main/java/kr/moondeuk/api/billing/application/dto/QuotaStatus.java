package kr.moondeuk.api.billing.application.dto;

public record QuotaStatus(int limit, int used) {

    public int remaining() {
        return Math.max(0, limit - used);
    }
}
