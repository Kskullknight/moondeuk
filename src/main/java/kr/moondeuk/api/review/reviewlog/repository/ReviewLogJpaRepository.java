package kr.moondeuk.api.review.reviewlog.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;

public interface ReviewLogJpaRepository extends JpaRepository<ReviewLogJpaEntity, String> {

    // 하드 삭제 purge 용
    void deleteAllByQuizIdIn(Collection<String> quizIds);
}
