package kr.moondeuk.api.exam.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ExamJpaRepository extends JpaRepository<ExamJpaEntity, String> {
    List<ExamJpaEntity> findByOwnerId(String ownerId);
}
