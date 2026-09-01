package kr.moondeuk.api.billing.domain.repository;

public interface GenerationUsageRepository {

    int findFileCount(String memberId, String periodKey);

    // 원자적 upsert — 동시 잡 완료 시에도 카운트 유실이 없어야 한다.
    void addFileCount(String memberId, String periodKey, int fileCount);

    // 예약 — file_count + fileCount 가 한도 이내일 때만 원자적으로 증가하고 true. 초과면 그대로 두고 false.
    // 동시 요청이 검사-후-증가 사이에 끼어들어 한도를 초과하는 것을 막는다(리뷰 F2).
    boolean tryReserve(String memberId, String periodKey, int fileCount, int limit);

    // 예약 해제 — 실패/취소분을 되돌린다. 0 미만으로는 내려가지 않는다(기간 경계 방어).
    void releaseFileCount(String memberId, String periodKey, int fileCount);
}
