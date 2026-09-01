package kr.moondeuk.api.billing.domain.repository;

public interface RevenueCatEventRepository {

    // 처음 본 이벤트면 기록하고 true, 이미 처리한 이벤트면 false (멱등 처리 게이트).
    boolean markProcessed(String eventId);
}
