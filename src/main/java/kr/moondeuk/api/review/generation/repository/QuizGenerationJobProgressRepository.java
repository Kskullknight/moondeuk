package kr.moondeuk.api.review.generation.repository;

// 생성 중 진행률만 올리는 전용 경로(DEV-655) — save 는 파일 행을 지우고 다시 넣으므로 진행률 신호마다 쓰지 않는다.
// 저장된 값보다 높을 때만 바뀌어, 병렬 신호가 늦게 도착해도 진행률이 줄지 않는다.
public interface QuizGenerationJobProgressRepository {

    void raiseProgress(String jobId, int progress);
}
