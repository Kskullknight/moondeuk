package kr.moondeuk.api.billing.domain.repository;

public interface GenerationUsageRepository {

    int findFileCount(String memberId, String periodKey);

    // 원자적 upsert — 동시 잡 완료 시에도 카운트 유실이 없어야 한다.
    void addFileCount(String memberId, String periodKey, int fileCount);
}
