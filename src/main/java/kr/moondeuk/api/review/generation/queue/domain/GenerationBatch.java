package kr.moondeuk.api.review.generation.queue.domain;

// 큐 경로의 개념 10개 묶음 하나(DEV-694, generation_batch). 생성 워커가 PENDING → GENERATED(생성 결과·버린 수),
// 필터 워커가 GENERATED → DONE(판정·유지 수). conceptsJson 은 [{conceptId, index, name, definition}] — index 는 청크 안 1-base 개념 번호.
public record GenerationBatch(
        String id,
        String chunkId,
        String jobId,
        String fileId,
        int batchIndex,
        Status status,
        String conceptsJson,
        String generatedJson,
        int dropped,
        String verdictsJson,
        int kept,
        String errorMessage) {

    public enum Status {
        PENDING, GENERATED, DONE, FAILED;

        public boolean terminal() {
            return this == DONE || this == FAILED;
        }
    }

    public static GenerationBatch pending(String id, String chunkId, String jobId, String fileId, int batchIndex,
                                          String conceptsJson) {
        return new GenerationBatch(id, chunkId, jobId, fileId, batchIndex, Status.PENDING, conceptsJson, null, 0, null,
                0, null);
    }
}
