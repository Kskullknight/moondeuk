package kr.moondeuk.api.review.generation.queue.domain;

// 큐 경로의 청크 하나 = 주제 하나(DEV-694, generation_chunk). id 는 topic.topic_id 로 그대로 쓴다.
// 상태: PENDING(청킹이 만듦) → CONCEPTED(개념 추출·묶음 수 확정) → COMPLETED(모든 묶음 종결) / SKIPPED(개념 없음) /
// COMPLETED(단어장 — 묶음 없이 vocab 만, 문항은 파일 마무리에서) / FAILED. sentencesJson 은 청크 문장(Fragment 목록, 쪽 라벨 포함).
public record GenerationChunk(
        String id,
        String jobId,
        String fileId,
        int seq,
        Status status,
        String text,
        String sentencesJson,
        String knowledgeType,
        String routeReason,
        String title,
        String learningGoal,
        String vocabJson,
        int batchesTotal,
        int batchesDone,
        int batchesFailed,
        String stage,
        String errorMessage) {

    public static final String VOCAB = "VOCAB";

    public enum Status {
        PENDING, CONCEPTED, COMPLETED, SKIPPED, FAILED;

        public boolean terminal() {
            return this == COMPLETED || this == SKIPPED || this == FAILED;
        }
    }

    public static GenerationChunk pending(String id, String jobId, String fileId, int seq, String text,
                                          String sentencesJson) {
        return new GenerationChunk(id, jobId, fileId, seq, Status.PENDING, text, sentencesJson, null, null, null, null,
                null, 0, 0, 0, null, null);
    }
}
