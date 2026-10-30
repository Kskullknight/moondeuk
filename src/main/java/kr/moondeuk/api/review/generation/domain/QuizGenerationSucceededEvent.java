package kr.moondeuk.api.review.generation.domain;

/**
 * 퀴즈 생성 잡이 SUCCEEDED 로 저장된 직후 한 번 발행되는 사건 (DEV-634).
 * 완료 문구 푸시가 구독한다. memberId·folderName 은 잡의 값(폴더 주인·확정 폴더명).
 */
public record QuizGenerationSucceededEvent(String jobId, String memberId, String folderId,
                                           String folderName, QuizGenerationMode mode) {
}
