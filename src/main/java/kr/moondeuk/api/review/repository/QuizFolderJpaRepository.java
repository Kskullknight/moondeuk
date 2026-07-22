package kr.moondeuk.api.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

interface QuizFolderJpaRepository extends JpaRepository<QuizFolderJpaEntity, String> {

    // quizId로 소유자·활성/삭제 상태를 조인해 읽기 모델로 투영한다.
    @Query("SELECT new kr.moondeuk.api.review.repository.QuizReviewAccess(" +
            "f.memberId, q.active, f.active, f.deleted) " +
            "FROM QuizFolderJpaEntity f JOIN f.quizzes q WHERE q.id = :quizId")
    Optional<QuizReviewAccess> findReviewAccessByQuizId(@Param("quizId") String quizId);
}
