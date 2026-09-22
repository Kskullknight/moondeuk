package kr.moondeuk.api.credit.api.dto;

public record AdminReverseRequest(String memberId, int amount, String refId, String memo) {
}
