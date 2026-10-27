package kr.moondeuk.api.review.reviewcard.repository;

// quizId로 복습 채점 권한/가용성을 판정하기 위한 읽기 모델(퀴즈+폴더 조인 결과).
public record QuizReviewAccess(String memberId, boolean quizActive, boolean quizDeleted,
                               boolean folderActive, boolean folderDeleted) {

    public boolean ownedBy(String memberId) {
        return this.memberId.equals(memberId);
    }

    // 활성·미삭제 퀴즈이면서 살아있는(활성·미삭제) 폴더에 속할 때만 복습 대상이다(Q10).
    public boolean available() {
        return quizActive && !quizDeleted && folderActive && !folderDeleted;
    }
}
